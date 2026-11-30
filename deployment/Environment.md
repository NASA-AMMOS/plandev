# Environment

This document provides detailed information about environment variables for each service in PlanDev.

- [PlanDev Gateway](#plandev-gateway)
- [PlanDev Merlin](#plandev-merlin)
- [PlanDev Scheduler](#plandev-scheduler)
- [PlanDev Sequencing](#plandev-sequencing)
- [PlanDev Workspaces](#plandev-workspaces)
- [PlanDev Action Server](#plandev-action-server)
- [PlanDev UI](#plandev-ui)
- [Hasura](#hasura)
- [Postgres](#postgres)
- [Database TLS](#database-tls)

## PlanDev Gateway

See the [environment variables document](https://github.com/NASA-AMMOS/plandev-gateway/blob/develop/docs/ENVIRONMENT.md) in the PlanDev Gateway repository.

## PlanDev Merlin

| Name                                  | Description                                                                                                                 | Type      | Default                         |
|---------------------------------------|-----------------------------------------------------------------------------------------------------------------------------|-----------|---------------------------------|
| `PLANDEV_DB`                          | The name of the PlanDev DB                                                                                                  | `string`  | plandev                         |
| `PLANDEV_DB_HOST`                     | The DB instance that Merlin will connect with                                                                               | `string`  | postgres                        |
| `PLANDEV_DB_PORT`                     | The DB instance port number that Merlin will connect with                                                                   | `number`  | 5432                            |
| `PLANDEV_DB_SSL_MODE`                 | TLS mode for Postgres connections: `disable`, `require`, `verify-ca` or `verify-full`. See [Database TLS](#database-tls)    | `string`  | (unset)                         |
| `PLANDEV_DB_SSL_ROOT_CERT`            | Path to a PEM CA certificate (bundle) used to verify the Postgres server. Required for `verify-ca` and `verify-full`        | `string`  | (unset)                         |
| `JAVA_OPTS`                           | Configuration for Merlin's logging level and output file                                                                    | `string`  | log level: warn. output: stderr |
| `MERLIN_PORT`                         | Port number for the Merlin server                                                                                           | `number`  | 27183                           |
| `MERLIN_LOCAL_STORE`                  | Local storage for Merlin in the container                                                                                   | `string`  | /usr/src/app/merlin_file_store  |
| `MERLIN_DB_USER`                      | Username of the Merlin DB User                                                                                              | `string`  | merlin_service                  |
| `MERLIN_DB_PASSWORD`                  | Password of the Merlin DB User                                                                                              | `string`  |                                 |
| `UNTRUE_PLAN_START`                   | Temporary solution to provide plan start time to models, should be set to a time that models will not fail to initialize on | `string`  |                                 |
| `ENABLE_CONTINUOUS_VALIDATION_THREAD` | Flag to enable a worker thread that continuously computes and caches activity directive validation results                  | `boolean` | true                            |
| `VALIDATION_THREAD_POLLING_PERIOD`    | Number of milliseconds the above worker thread should wait before querying the database for new, unvalidated directives     | `string`  | 500                             |

## PlanDev Merlin Worker

| Name                                     | Description                                                                                                                 | Type     | Default                                      |
|------------------------------------------|-----------------------------------------------------------------------------------------------------------------------------|----------|----------------------------------------------|
| `PLANDEV_DB`                             | The name of the PlanDev DB                                                                                                  | `string` | plandev                                      |
| `PLANDEV_DB_HOST`                        | The DB instance that Merlin will connect with                                                                               | `string` | postgres                                     |
| `PLANDEV_DB_PORT`                        | The DB instance port number that Merlin will connect with                                                                   | `number` | 5432                                         |
| `PLANDEV_DB_SSL_MODE`                    | TLS mode for Postgres connections: `disable`, `require`, `verify-ca` or `verify-full`. See [Database TLS](#database-tls)    | `string` | (unset)                                      |
| `PLANDEV_DB_SSL_ROOT_CERT`               | Path to a PEM CA certificate (bundle) used to verify the Postgres server. Required for `verify-ca` and `verify-full`        | `string` | (unset)                                      |
| `JAVA_OPTS`                              | Configuration for Merlin's logging level and output file                                                                    | `string` | log level: warn. output: stderr              |
| `MERLIN_WORKER_LOCAL_STORE`              | The local storage as for the Merlin container                                                                               | `string` | /usr/src/app/merlin_file_store               |
| `MERLIN_DB_USER`                         | Username of the Merlin DB User                                                                                              | `string` | merlin_service                               |
| `MERLIN_DB_PASSWORD`                     | Password of the Merlin DB User                                                                                              | `string` | (this must the same as the Merlin container) |
| `SIMULATION_PROGRESS_POLL_PERIOD_MILLIS` | Cadence at which the worker will report simulation progress to the database.                                                | `number` | 5000                                         |
| `UNTRUE_PLAN_START`                      | Temporary solution to provide plan start time to models, should be set to a time that models will not fail to initialize on | `string` |                                              |

## PlanDev Scheduler

| Name                          | Description                                                      | Type     | Default                         |
|-------------------------------|------------------------------------------------------------------|----------|---------------------------------|
| `PLANDEV_DB`                  | The name of the PlanDev DB                                       | `string` | plandev                         |
| `PLANDEV_DB_HOST`             | The DB instance that the Scheduler will connect with             | `string` | postgres                        |
| `PLANDEV_DB_PORT`             | The DB instance port number that the Scheduler will connect with | `number` | 5432                            |
| `PLANDEV_DB_SSL_MODE`         | TLS mode for Postgres connections: `disable`, `require`, `verify-ca` or `verify-full`. See [Database TLS](#database-tls) | `string` | (unset)                         |
| `PLANDEV_DB_SSL_ROOT_CERT`    | Path to a PEM CA certificate (bundle) used to verify the Postgres server. Required for `verify-ca` and `verify-full` | `string` | (unset)                         |
| `HASURA_GRAPHQL_ADMIN_SECRET` | The admin secret for Hasura which gives admin access if used.    | `string` |                                 |
| `JAVA_OPTS`                   | Configuration for the scheduler's logging level and output file  | `string` | log level: warn. output: stderr |
| `MERLIN_GRAPHQL_URL`          | URI of the Merlin graphql interface to call                      | `string` | http://hasura:8080/v1/graphql   |
| `SCHEDULER_DB_USER`           | Username of the Scheduler DB User                                | `string` | scheduler_service               |
| `SCHEDULER_DB_PASSWORD`       | Password of the Scheduler DB User                                | `string` |                                 |
| `SCHEDULER_PORT`              | Port number for the scheduler server                             | `number` | 27185                           |

## PlanDev Scheduler Worker

| Name                               | Description                                                                                             | Type     | Default                          |
|------------------------------------|---------------------------------------------------------------------------------------------------------|----------|----------------------------------|
| `PLANDEV_DB`                       | The name of the PlanDev DB                                                                              | `string` | plandev                          |
| `PLANDEV_DB_HOST`                  | The DB instance that the Scheduler will connect with                                                    | `string` | postgres                         |
| `PLANDEV_DB_PORT`                  | The DB instance port number that the Scheduler will connect with                                        | `number` | 5432                             |
| `PLANDEV_DB_SSL_MODE`              | TLS mode for Postgres connections: `disable`, `require`, `verify-ca` or `verify-full`. See [Database TLS](#database-tls) | `string` | (unset)                          |
| `PLANDEV_DB_SSL_ROOT_CERT`         | Path to a PEM CA certificate (bundle) used to verify the Postgres server. Required for `verify-ca` and `verify-full` | `string` | (unset)                          |
| `HASURA_GRAPHQL_ADMIN_SECRET`      | The admin secret for Hasura which gives admin access if used.                                           | `string` |                                  |
| `JAVA_OPTS`                        | Configuration for the scheduler's logging level and output file                                         | `string` | log level: warn. output: stderr  |
| `MERLIN_GRAPHQL_URL`               | URI of the Merlin graphql interface to call                                                             | `string` | http://hasura:8080/v1/graphql    |
| `MERLIN_LOCAL_STORE`               | Local storage for Merlin in the container (for backdoor jar access)                                     | `string` | /usr/src/app/merlin_file_store   |
| `SCHEDULER_DB_USER`                | Username of the Scheduler DB User                                                                       | `string` | scheduler_service                |
| `SCHEDULER_DB_PASSWORD`            | Password of the Scheduler DB User                                                                       | `string` |                                  |
| `SCHEDULER_OUTPUT_MODE`            | How scheduler output is sent back to PlanDev                                                            | `string` | UpdateInputPlanWithNewActivities |
| `MAX_NB_CACHED_SIMULATION_ENGINES` | The maximum number of simulation engines to cache in memory during a scheduling run. Must be at least 1 | `number` | 1                                |

## PlanDev Sequencing

| Name                          | Description                                                                                   | Type     | Default                            |
|-------------------------------|-----------------------------------------------------------------------------------------------|----------|------------------------------------|
| `PLANDEV_DB`                  | The name of the PlanDev DB                                                                    | `string` | plandev                            |
| `PLANDEV_DB_HOST`             | Hostname of Postgres instance                                                                 | `string` | postgres                           |
| `PLANDEV_DB_PORT`             | Port of Postgres instance                                                                     | `number` | 5432                               |
| `PLANDEV_DB_SSL_MODE`         | TLS mode for Postgres connections: `disable`, `require`, `verify-ca` or `verify-full`. See [Database TLS](#database-tls) | `string` | (unset)                            |
| `PLANDEV_DB_SSL_ROOT_CERT`    | Path to a PEM CA certificate (bundle) used to verify the Postgres server. Required for `verify-ca` and `verify-full` | `string` | (unset)                            |
| `HASURA_GRAPHQL_ADMIN_SECRET` | The admin secret for Hasura which gives admin access if used.                                 | `string` |                                    |
| `LOG_FILE`                    | Either an output filepath to log to, or 'console'                                             | `string` | console                            |
| `LOG_LEVEL`                   | Logging level for filtering logs                                                              | `string` | warn                               |
| `MERLIN_GRAPHQL_URL`          | URI of the PlanDev GraphQL API                                                                | `string` | http://hasura:8080/v1/graphql      |
| `SEQUENCING_DB_USER`          | Username of the Sequencing DB User                                                            | `string` | sequencing_service                 |
| `SEQUENCING_LOCAL_STORE`      | Local storage file storage in the container                                                   | `string` | /usr/src/app/sequencing_file_store |
| `SEQUENCING_SERVER_PORT`      | Port the server listens on                                                                    | `number` | 27184                              |
| `SEQUENCING_LANGUAGE`         | The language that sequences are generated in when using templates ("SEQN", "STOL", or "TEXT") | `string` | "SEQN"                             |

## PlanDev Workspaces

| Name                                    | Description                                                              | Type     | Default                       |
|-----------------------------------------|--------------------------------------------------------------------------|----------|-------------------------------|
| `PLANDEV_DB`                            | The name of the PlanDev DB                                               | `string` | plandev                       |
| `PLANDEV_DB_HOST`                       | Hostname of Postgres instance                                            | `string` | postgres                      |
| `PLANDEV_DB_PORT`                       | Port of Postgres instance                                                | `number` | 5432                          |
| `PLANDEV_DB_SSL_MODE`                   | TLS mode for Postgres connections: `disable`, `require`, `verify-ca` or `verify-full`. See [Database TLS](#database-tls) | `string` | (unset)                       |
| `PLANDEV_DB_SSL_ROOT_CERT`              | Path to a PEM CA certificate (bundle) used to verify the Postgres server. Required for `verify-ca` and `verify-full` | `string` | (unset)                       |
| `SEQUENCING_DB_USER`                    | Username of the Sequencing DB User                                       | `string` | sequencing_service            |
| `SEQUENCING_DB_PASSWORD`                | Password of the Sequencing DB User                                       | `string` |                               |
| `WORKSPACE_STORE`                       | Local storage for Workspace files within the contaner                    | `string` | /usr/src/ws                   |
| `WORKSPACE_PORT`                        | Port within the container the server will run on                         | `number` | 28000                         |
| `HASURA_GRAPHQL_JWT_SECRET`             | The JWT secret for JSON web token auth                                   | `string` |                               |
| `HASURA_GRAPHQL_ADMIN_SECRET`           | The admin secret for Hasura which gives admin access if used.            | `string` |                               |
| `HASURA_GRAPHQL_URL`                    | URI of the PlanDev GraphQL API from within the container                 | `string` | http://hasura:8080/v1/graphql |
| `WORKSPACE_REVISION_NAMING_CONVENTION`  | Naming convention to use for file revisions - "NUMERIC" or "ALPHABETIC"* | `string` | NUMERIC                       |

**NOTE:** When using `WORKSPACE_REVISION_NAMING_CONVENTION`, you must also set the the variable `PUBLIC_WORKSPACE_REVISION_NAMING_CONVENTION` on the
Plandev UI container to the same value, or else the UI will not behave correctly. See the [UI environment variables document](https://github.com/NASA-AMMOS/plandev-ui/blob/develop/docs/ENVIRONMENT.md)


## PlanDev Action Server

| Name                          | Description                                                                                                   | Type     | Default                        |
|-------------------------------|---------------------------------------------------------------------------------------------------------------|----------|--------------------------------|
| `PLANDEV_DB`                  | The name of the PlanDev DB                                                                                    | `string` | plandev                        |
| `PLANDEV_DB_HOST`             | Hostname of Postgres instance                                                                                 | `string` | postgres                       |
| `PLANDEV_DB_PORT`             | Port of Postgres instance                                                                                     | `number` | 5432                           |
| `PLANDEV_DB_SSL_MODE`         | TLS mode for Postgres connections: `disable`, `require`, `verify-ca` or `verify-full`. See [Database TLS](#database-tls) | `string` | (unset)                        |
| `PLANDEV_DB_SSL_ROOT_CERT`    | Path to a PEM CA certificate (bundle) used to verify the Postgres server. Required for `verify-ca` and `verify-full` | `string` | (unset)                        |
| `ACTION_COOKIE_NAMES`         | Comma-separated list of browser cookie names to extract and forward to actions as secrets (e.g. `ssosession`) | `string` |                                |
| `ACTION_CORS_ALLOWED_ORIGIN`  | Allowed CORS origin for the action server. If unset, reflects the request's `Origin` header                   | `string` |                                |
| `ACTION_DB_USER`              | Username of the Action Server DB User                                                                         | `string` |                                |
| `ACTION_DB_PASSWORD`          | Password of the Action Server DB User                                                                         | `string` |                                |
| `ACTION_LOCAL_STORE`          | Local storage for the action server in the container                                                          | `string` | /usr/src/app/action_file_store |
| `ACTION_WORKER_NUM`           | Number of action worker threads                                                                               | `number` | 1                              |
| `ACTION_MAX_WORKER_NUM`       | Maximum number of action worker threads                                                                       | `number` | 1                              |
| `HASURA_GRAPHQL_JWT_SECRET`   | The JWT secret for JSON web token auth                                                                        | `string` |                                |
| `LOG_FILE`                    | Either an output filepath to log to, or 'console'                                                             | `string` | console                        |
| `LOG_LEVEL`                   | Logging level for filtering logs                                                                              | `string` | debug                          |
| `MERLIN_GRAPHQL_URL`          | URI of the PlanDev GraphQL API                                                                                | `string` | http://hasura:8080/v1/graphql  |

## PlanDev UI

See the [environment variables document](https://github.com/NASA-AMMOS/plandev-ui/blob/develop/docs/ENVIRONMENT.md) in the PlanDev UI repository.

## Hasura

| Name                                     | Description                                                   | Type     |
|------------------------------------------|---------------------------------------------------------------|----------|
| `PLANDEV_DATABASE_URL`                   | Url of the PlanDev Postgres database.                         | `string` |
| `PLANDEV_MERLIN_URL`                     | Url of the Merlin service.                                    | `string` |
| `PLANDEV_SCHEDULER_URL`                  | Url of the Scheduler service.                                 | `string` |
| `PLANDEV_SEQUENCING_URL`                 | Url of the Sequencing service.                                | `string` |
| `HASURA_GRAPHQL_ADMIN_SECRET`            | The admin secret for Hasura which gives admin access if used. | `string` |
| `HASURA_GRAPHQL_JWT_SECRET`              | The JWT secret for JSON web token auth. Also in Gateway.      | `string` |

Additionally, Hasura provides documentation on it's own environment variables you can use to fine-tune your deployment:

1. [graphql-engine](https://hasura.io/docs/latest/graphql/core/deployment/graphql-engine-flags/reference.html#server-flag-reference)
2. [metadata and migrations](https://hasura.io/docs/latest/graphql/core/migrations/advanced/auto-apply-migrations.html#applying-migrations)

## Postgres

The default PlanDev deployment uses the default Postgres environment. See the [Docker Postgres documentation](https://hub.docker.com/_/postgres) for more complete information on those environment variables and how to use them.

| Name                     | Description                                                  | Type     |
|--------------------------|--------------------------------------------------------------|----------|
| `PLANDEV_USERNAME`       | Username of the PlanDev DB User, which owns the PlanDev DB   | `string` |
| `PLANDEV_PASSWORD`       | Password of the PlanDev DB User, which owns the PlanDev DB   | `string` |
| `GATEWAY_DB_USER`        | Username of the Gateway DB User                              | `string` |
| `GATEWAY_DB_PASSWORD`    | Password of the Gateway DB User                              | `string` |
| `MERLIN_DB_USER`         | Password of the Merlin DB User                               | `string` |
| `MERLIN_DB_PASSWORD`     | Password of the Merlin DB User                               | `string` |
| `SCHEDULER_DB_USER`      | Username of the Scheduler DB User.                           | `string` |
| `SCHEDULER_DB_PASSWORD`  | Password of the Scheduler DB User                            | `string` |
| `SEQUENCING_DB_USER`     | Username of the Sequencing DB User.                          | `string` |
| `SEQUENCING_DB_PASSWORD` | Password of the Sequencing DB User                           | `string` |

[svelte-kit-adapter-node-docs]: https://github.com/sveltejs/kit/blob/master/packages/adapter-node/README.md

## Database TLS

TLS between PlanDev services and Postgres is opt-in. Set the same two variables on every service that connects to Postgres (Merlin, Merlin Worker, Scheduler, Scheduler Worker, Sequencing, Workspaces, Action Server and the [Gateway](https://github.com/NASA-AMMOS/plandev-gateway/blob/develop/docs/ENVIRONMENT.md)), and configure Hasura through its connection URLs as described below.

| `PLANDEV_DB_SSL_MODE` | Encrypted | Server certificate chain verified | Host name verified |
|-----------------------|-----------|-----------------------------------|--------------------|
| (unset)               | Unchanged driver default (see below) | Unchanged | Unchanged |
| `disable`             | No        | No                                | No                 |
| `require`             | Yes       | No                                | No                 |
| `verify-ca`           | Yes       | Yes                               | No                 |
| `verify-full`         | Yes       | Yes                               | Yes                |

- `verify-full` is recommended for production.
- `verify-ca` and `verify-full` require `PLANDEV_DB_SSL_ROOT_CERT`, the path inside the container to a PEM file containing one or more CA certificates (for example the [AWS RDS global bundle](https://docs.aws.amazon.com/AmazonRDS/latest/UserGuide/UsingWithRDS.SSL.html)). Mount it read-only.
- Services refuse to start if the mode is not one of the values above, if a `verify-*` mode is set without a root certificate, if the root certificate file is missing, unreadable or not a valid PEM certificate, or if `PLANDEV_DB_SSL_ROOT_CERT` is set while the mode is unset or `disable`. `prefer` and `allow` are intentionally not supported because they can fall back to an unencrypted connection.
- In `require` mode the server certificate is not verified, even if `PLANDEV_DB_SSL_ROOT_CERT` is set (the file is still validated at startup). This matches pgjdbc; note that libpq (used by Hasura) instead verifies the chain when a root certificate is given.
- When both variables are unset, nothing changes: the Java services keep the pgjdbc default (`prefer`: TLS without verification if the server offers it, otherwise plaintext) and the Node services keep the node-postgres default (no TLS unless the standard `PGSSLMODE` variable is set).
- Empty values (e.g. `PLANDEV_DB_SSL_MODE: ""`) are treated as unset.
- Restart the services after replacing the CA bundle; the Node services read it once at startup.

### Hasura

Hasura does not read the variables above. It connects with `PLANDEV_DATABASE_URL` and `HASURA_GRAPHQL_METADATA_DATABASE_URL`, which accept the standard libpq `sslmode` and `sslrootcert` query parameters. Append them to both URLs, keeping existing parameters such as `options`:

```
postgres://user:password@db.example.com:5432/plandev?options=-c%20search_path%3D...&sslmode=verify-full&sslrootcert=/etc/plandev/certs/rds-global-bundle.pem
```

The certificate path must exist inside the Hasura container, so mount the same CA bundle there. Credentials containing reserved URL characters must be percent-encoded.

### AWS RDS and Aurora

The server side is controlled by the `rds.force_ssl` parameter. When it is `1`, the server rejects unencrypted connections and PlanDev must use `require`, `verify-ca` or `verify-full`. Its default is `1` for RDS for PostgreSQL 15 and later and for Aurora PostgreSQL 17 and later, and `0` for older versions; to change it, use a custom (cluster) parameter group. Download the [RDS CA bundle](https://docs.aws.amazon.com/AmazonRDS/latest/UserGuide/UsingWithRDS.SSL.html) (`global-bundle.pem`), mount it into every PlanDev container and Hasura, and use `verify-full` with the instance or cluster endpoint as `PLANDEV_DB_HOST`.

### Troubleshooting

| Error | Likely cause |
|-------|--------------|
| `The server does not support SSL connections` | The server has TLS disabled but a TLS mode is set. |
| `unable to verify the first certificate` / `self-signed certificate in certificate chain` / `PKIX path building failed` | `PLANDEV_DB_SSL_ROOT_CERT` does not contain the CA that signed the server certificate. |
| `Hostname/IP does not match certificate's altnames` / `The hostname ... could not be verified` | `verify-full` with a `PLANDEV_DB_HOST` that is not in the server certificate. Use the name in the certificate, or `verify-ca` if that is not possible. |
| `PLANDEV_DB_SSL_ROOT_CERT ... could not be read` / `... does not exist or is not a regular file` | The file is not mounted, the path is wrong, or the container user cannot read it. |
