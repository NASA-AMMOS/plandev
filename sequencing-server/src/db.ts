import type { Pool, PoolConfig } from 'pg';
import pg from 'pg';
import getLogger from './utils/logger.js';
import { getEnv } from './env.js';
import { getDbSslConfig } from './utils/dbSsl.js';

const { Pool: DbPool } = pg;

const {
  PLANDEV_DB: database,
  PLANDEV_DB_HOST: host,
  PLANDEV_DB_PORT: port,
  PLANDEV_DB_SSL_MODE: sslMode,
  PLANDEV_DB_SSL_ROOT_CERT: sslRootCert,
  SEQUENCING_DB_USER: user,
  SEQUENCING_DB_PASSWORD: password,
} = getEnv();

const logger = getLogger('packages/db/db');

// Validated at import time (outside init's try/catch) so an invalid TLS configuration fails at startup.
// `undefined` means unset: the `ssl` key is omitted to keep node-postgres defaults.
const ssl = getDbSslConfig(sslMode, sslRootCert, host);

export class DbExpansion {
  private static pool: Pool;

  static getDb(): Pool {
    return DbExpansion.pool;
  }

  static init() {
    try {
      const config: PoolConfig = {
        database,
        host,
        password,
        port: parseInt(port, 10),
        user,
        ...(ssl === undefined ? {} : { ssl }),
      };

      logger.info(`Postgres Config:`);
      logger.info(`
      {
         database: ${config.database},
         host: ${config.host},
         port: ${config.port},
         sslMode: ${sslMode.trim() || '(unset)'}
      }`);

      DbExpansion.pool = new DbPool(config);
    } catch (error) {
      logger.error(error);
    }
  }
}
