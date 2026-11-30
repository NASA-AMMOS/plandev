import { mkdtempSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { getDbSslConfig } from '../src/utils/dbSsl.js';

const fixtures = join(process.cwd(), 'test', 'fixtures', 'db-ssl');
const caPath = join(fixtures, 'ca.pem');
const scratch = mkdtempSync(join(tmpdir(), 'db-ssl-'));

describe('getDbSslConfig', () => {
  it('keeps the node-postgres default when unset or empty', () => {
    expect(getDbSslConfig(undefined, undefined)).toBeUndefined();
    expect(getDbSslConfig('', '')).toBeUndefined();
  });

  it('maps each mode to the node-postgres ssl option', () => {
    expect(getDbSslConfig('disable', '')).toBe(false);
    expect(getDbSslConfig('require', '')).toEqual({ rejectUnauthorized: false });

    const verifyCa = getDbSslConfig('verify-ca', caPath);
    expect(verifyCa).toMatchObject({ rejectUnauthorized: true });
    expect(verifyCa && verifyCa.ca).toHaveLength(1);
    expect(verifyCa && verifyCa.checkServerIdentity?.('any-host', {} as never)).toBeUndefined();

    const verifyFull = getDbSslConfig('verify-full', join(fixtures, 'ca-bundle.pem'));
    expect(verifyFull).toMatchObject({ rejectUnauthorized: true });
    expect(verifyFull && verifyFull.ca).toHaveLength(2);
    expect(verifyFull && verifyFull.checkServerIdentity).toBeUndefined();
  });

  it('rejects invalid configuration', () => {
    const notPem = join(scratch, 'not-pem.pem');
    writeFileSync(notPem, 'not a certificate\n');

    expect(() => getDbSslConfig('prefer', '')).toThrow(/Unsupported PLANDEV_DB_SSL_MODE/);
    expect(() => getDbSslConfig('', caPath)).toThrow(/PLANDEV_DB_SSL_MODE is not/);
    expect(() => getDbSslConfig('disable', caPath)).toThrow(/"disable"/);
    expect(() => getDbSslConfig('verify-full', '')).toThrow(/PLANDEV_DB_SSL_ROOT_CERT is not set/);
    expect(() => getDbSslConfig('verify-ca', join(scratch, 'missing.pem'))).toThrow(/could not be read/);
    expect(() => getDbSslConfig('verify-full', notPem)).toThrow(/does not contain a PEM certificate/);
    expect(() => getDbSslConfig('verify-full', join(fixtures, 'malformed.pem'))).toThrow(
      /contains an invalid certificate/,
    );
  });
});

describe('sequencing-server pool', () => {
  const saved = { ...process.env };
  afterAll(() => {
    process.env = saved;
  });

  it('passes the TLS settings to node-postgres', async () => {
    process.env['PLANDEV_DB_SSL_MODE'] = 'verify-full';
    process.env['PLANDEV_DB_SSL_ROOT_CERT'] = caPath;
    const { DbExpansion } = await import('../src/db.js');
    DbExpansion.init(); // creates the pool without connecting
    const ssl = (DbExpansion.getDb() as unknown as { options: { ssl?: { rejectUnauthorized: boolean; ca: string[] } } })
      .options.ssl;
    expect(ssl).toBeDefined();
    expect(ssl?.rejectUnauthorized).toBe(true);
    expect(ssl?.ca).toHaveLength(1);
    await DbExpansion.getDb().end();
  });
});
