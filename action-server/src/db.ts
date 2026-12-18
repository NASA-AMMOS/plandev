import type { Pool } from "pg";
import pg from "pg";
import { configuration } from "./config";
import { getDbSslConfig } from "./utils/dbSsl";
import logger from "./utils/logger";

const { PLANDEV_DB, PLANDEV_DB_HOST, PLANDEV_DB_PORT, PLANDEV_DB_SSL_MODE, PLANDEV_DB_SSL_ROOT_CERT, ACTION_DB_USER, ACTION_DB_PASSWORD } =
  configuration();

// Validated at import time so an invalid TLS configuration fails at startup.
// `undefined` means unset: the `ssl` key is omitted to keep node-postgres defaults.
const ssl = getDbSslConfig(PLANDEV_DB_SSL_MODE, PLANDEV_DB_SSL_ROOT_CERT, PLANDEV_DB_HOST);

export class ActionsDbManager {
  private static pool: Pool;

  static getDb(): Pool {
    // singleton DB pool, shared by the process
    // saved as a static to prevent accidental re-initialization
    if (ActionsDbManager.pool) return ActionsDbManager.pool;

    try {
      logger.info(`Creating PG pool`);
      ActionsDbManager.pool = new pg.Pool({
        host: PLANDEV_DB_HOST,
        port: parseInt(PLANDEV_DB_PORT),
        database: PLANDEV_DB,
        user: ACTION_DB_USER,
        password: ACTION_DB_PASSWORD,
        max: 3,
        min: 3,
        ...(ssl === undefined ? {} : { ssl }),
      });
      return ActionsDbManager.pool;
    } catch (error) {
      logger.error(error);
      throw error;
    }
  }
}
