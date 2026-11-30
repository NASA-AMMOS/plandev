import { X509Certificate } from 'node:crypto';
import { readFileSync, statSync } from 'node:fs';
import { checkServerIdentity } from 'node:tls';
import type { ConnectionOptions } from 'node:tls';

export const DB_SSL_MODES = ['disable', 'require', 'verify-ca', 'verify-full'] as const;
export type DbSslMode = (typeof DB_SSL_MODES)[number];

function isDbSslMode(mode: string): mode is DbSslMode {
  return (DB_SSL_MODES as readonly string[]).includes(mode);
}

function readRootCert(path: string): string[] {
  let contents: string;

  try {
    if (!statSync(path).isFile()) {
      throw new Error('not a regular file');
    }

    contents = readFileSync(path, 'utf8');
  } catch (error) {
    throw new Error(`PLANDEV_DB_SSL_ROOT_CERT "${path}" could not be read: ${(error as Error).message}`);
  }

  const certificates = contents.match(/-----BEGIN CERTIFICATE-----[\s\S]*?-----END CERTIFICATE-----/g);

  if (certificates === null) {
    throw new Error(`PLANDEV_DB_SSL_ROOT_CERT "${path}" does not contain a PEM certificate.`);
  }

  // Do not silently discard incomplete certificates or other PEM blocks.
  const delimiters = contents.match(/-{3,}\s*(?:BEGIN|END)\b/g) ?? [];
  if (delimiters.length !== certificates.length * 2) {
    throw new Error(`PLANDEV_DB_SSL_ROOT_CERT "${path}" contains an invalid certificate.`);
  }

  return certificates.map(certificate => {
    try {
      // Parse each certificate so a malformed bundle fails at startup, not at first connection.
      return new X509Certificate(certificate).toString();
    } catch {
      throw new Error(`PLANDEV_DB_SSL_ROOT_CERT "${path}" contains an invalid certificate.`);
    }
  });
}

/**
 * Maps PLANDEV_DB_SSL_MODE and PLANDEV_DB_SSL_ROOT_CERT to the node-postgres `ssl` pool option.
 *
 * Returns `undefined` when both variables are unset or empty. Callers must then omit the `ssl` key
 * entirely (not pass `ssl: false`), so node-postgres keeps its existing default behaviour,
 * including honouring PGSSLMODE.
 *
 * Throws on any invalid configuration, so the service fails at startup instead of silently
 * connecting with weaker settings than requested.
 *
 * Modes: `disable` uses no TLS. `require` uses TLS without verifying the server certificate
 * (same as pgjdbc; a root cert is validated but not used). `verify-ca` verifies the certificate
 * chain against the root cert but not the host name. `verify-full` verifies the chain and the host name.
 */
export function getDbSslConfig(
  sslMode: string | undefined,
  sslRootCert: string | undefined,
  host: string,
): false | ConnectionOptions | undefined {
  const mode = sslMode?.trim() || undefined;
  const rootCertPath = sslRootCert?.trim() || undefined;

  if (mode === undefined) {
    if (rootCertPath !== undefined) {
      throw new Error(
        'PLANDEV_DB_SSL_ROOT_CERT is set but PLANDEV_DB_SSL_MODE is not. ' +
          'Set PLANDEV_DB_SSL_MODE to verify-ca or verify-full to verify the server certificate.',
      );
    }

    return undefined;
  }

  if (!isDbSslMode(mode)) {
    throw new Error(`Unsupported PLANDEV_DB_SSL_MODE "${mode}". Expected one of: ${DB_SSL_MODES.join(', ')}.`);
  }

  if (mode === 'disable') {
    if (rootCertPath !== undefined) {
      throw new Error('PLANDEV_DB_SSL_ROOT_CERT is set but PLANDEV_DB_SSL_MODE is "disable".');
    }

    return false;
  }

  if (rootCertPath === undefined) {
    if (mode === 'require') {
      return { rejectUnauthorized: false };
    }

    throw new Error(`PLANDEV_DB_SSL_MODE is "${mode}" but PLANDEV_DB_SSL_ROOT_CERT is not set.`);
  }

  const ca = readRootCert(rootCertPath);

  switch (mode) {
    case 'require': {
      return { rejectUnauthorized: false };
    }
    case 'verify-ca': {
      // Chain verification stays on; only the host name check is skipped.
      return { ca, checkServerIdentity: () => undefined, rejectUnauthorized: true };
    }
    case 'verify-full': {
      return {
        ca,
        rejectUnauthorized: true,
        checkServerIdentity: (_servername, cert) => checkServerIdentity(host, cert),
      };
    }
  }
}
