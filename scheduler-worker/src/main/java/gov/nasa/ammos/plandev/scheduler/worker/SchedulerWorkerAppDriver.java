package gov.nasa.ammos.plandev.scheduler.worker;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import gov.nasa.ammos.plandev.json.FormattedError;
import gov.nasa.ammos.plandev.scheduler.server.ResultsProtocol;
import gov.nasa.ammos.plandev.scheduler.server.config.PlanOutputMode;
import gov.nasa.ammos.plandev.scheduler.server.config.PostgresStore;
import gov.nasa.ammos.plandev.scheduler.server.config.Store;
import gov.nasa.ammos.plandev.scheduler.server.models.SpecificationId;
import gov.nasa.ammos.plandev.scheduler.server.remotes.postgres.PostgresResultsCellRepository;
import gov.nasa.ammos.plandev.scheduler.server.remotes.postgres.PostgresSpecificationRepository;
import gov.nasa.ammos.plandev.scheduler.server.remotes.postgres.SpecificationRevisionData;
import gov.nasa.ammos.plandev.scheduler.server.services.GraphQLMerlinDatabaseService;
import gov.nasa.ammos.plandev.scheduler.server.services.ScheduleRequest;
import gov.nasa.ammos.plandev.scheduler.server.services.SpecificationService;
import gov.nasa.ammos.plandev.scheduler.server.services.UnexpectedSubtypeError;
import gov.nasa.ammos.plandev.scheduler.worker.postgres.PostgresSchedulingRequestNotificationPayload;
import gov.nasa.ammos.plandev.scheduler.worker.services.SchedulingDSLCompilationService;
import gov.nasa.ammos.plandev.scheduler.worker.services.SynchronousSchedulerAgent;
import io.javalin.Javalin;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class SchedulerWorkerAppDriver {
  private static final Logger logger = LoggerFactory.getLogger(SchedulerWorkerAppDriver.class);

  public static void main(String[] args) throws Exception {
    final var configuration = loadConfiguration();

    final var merlinDatabaseService = new GraphQLMerlinDatabaseService(configuration.merlinGraphqlURI(), configuration.hasuraGraphQlAdminSecret());

    final SchedulingDSLCompilationService schedulingDSLCompilationService;
    try {
      schedulingDSLCompilationService = new SchedulingDSLCompilationService();
    } catch (final IOException e) {
      throw new Error("Failed to start SchedulingDSLCompilationService", e);
    }

    Runtime.getRuntime().addShutdownHook(new Thread(schedulingDSLCompilationService::close));

    final var store = configuration.store();
    if (!(store instanceof final PostgresStore postgresStore)) {
      throw new UnexpectedSubtypeError(Store.class, store);
    }
    final var hikariConfig = new HikariConfig();
    hikariConfig.setDataSourceClassName("org.postgresql.ds.PGSimpleDataSource");
    hikariConfig.addDataSourceProperty("serverName", postgresStore.server());
    hikariConfig.addDataSourceProperty("portNumber", postgresStore.port());
    hikariConfig.addDataSourceProperty("databaseName", postgresStore.database());
    hikariConfig.addDataSourceProperty("applicationName", "Scheduler Worker");
    postgresStore.sslDataSourceProperties().forEach(hikariConfig::addDataSourceProperty);
    hikariConfig.setUsername(postgresStore.user());
    hikariConfig.setPassword(postgresStore.password());
    hikariConfig.setMaximumPoolSize(2);

    hikariConfig.setConnectionInitSql("set time zone 'UTC'");

    final var hikariDataSource = new HikariDataSource(hikariConfig);

    final var stores = new Stores(
      new PostgresSpecificationRepository(hikariDataSource),
      new PostgresResultsCellRepository(hikariDataSource));

    final var specificationService = new SpecificationService(stores.specifications());
    final var scheduleAgent = new SynchronousSchedulerAgent(specificationService,
        merlinDatabaseService,
        configuration.merlinFileStore(),
        configuration.outputMode(),
        schedulingDSLCompilationService);

    final var notificationQueue = new LinkedBlockingQueue<PostgresSchedulingRequestNotificationPayload>();
    final var listenAction = new ListenSchedulerCapability(hikariDataSource, notificationQueue);
    final var canceledListener = new SchedulingCanceledListener();
    final var listenThread = listenAction.registerListener(canceledListener);

    final var app = Javalin.create(config -> {
      config.concurrency.useVirtualThreads = true;
      config.startup.showJavalinBanner = false;
      config.router.ignoreTrailingSlashes = true;
      config.routes.get("/health", ctx -> ctx.status(200));
    });

    try {
      app.start(8080);

      while (listenThread.isAlive()) {
        final var notification = notificationQueue.poll(1, TimeUnit.MINUTES);
        if (notification == null) continue;
        final var specificationRevision = notification.specificationRevision();
        final var planRevision = notification.planRevision();
        final var specificationId = new SpecificationId(notification.specificationId());
        final var analysisId = notification.analysisId();

        // Register as early as possible to avoid potentially missing a canceled signal
        canceledListener.register(specificationId);

        final Optional<ResultsProtocol.OwnerRole> owner = stores.results().claim(analysisId);
        if (owner.isEmpty()) {
          canceledListener.unregister();
          continue;
        }

        final var revisionData = new SpecificationRevisionData(specificationRevision, planRevision);
        final ResultsProtocol.WriterRole writer = owner.get();
        try {
          scheduleAgent.schedule(
              new ScheduleRequest(specificationId, revisionData),
              writer,
              canceledListener,
              configuration.maxCachedSimulationEngines());
        } catch (final Throwable ex) {
          final var formattedError = new FormattedError(
              FormattedError.AerieService.SCHEDULER_WORKER,
              "UNEXPECTED_SCHEDULER_EXCEPTION",
              "Something went wrong while scheduling",
              ex);
          writer.failWith(b -> b
              .type(formattedError.getType())
              .message(formattedError.getMessage())
              .data(formattedError.toJson())
              .trace(ex));
          ex.printStackTrace(System.err);
        }
        finally {
          canceledListener.unregister();
        }
      }
    } finally {
      // Kill the listen thread and server
      listenThread.interrupt();
      app.stop();
    }
  }

  private static String getEnv(final String key, final String fallback){
    final var env = System.getenv(key);
    return env == null ? fallback : env;
  }

  private static WorkerAppConfiguration loadConfiguration() {
    int maxNbCachedSimulationEngine = Integer.parseInt(getEnv("MAX_NB_CACHED_SIMULATION_ENGINES", "1"));
    if (maxNbCachedSimulationEngine < 1) {
      logger.warn("MAX_NB_CACHED_SIMULATION_ENGINES is " + maxNbCachedSimulationEngine + " but minimum is 1. Setting to 1.");
      maxNbCachedSimulationEngine = 1;
    }
    return new WorkerAppConfiguration(
        new PostgresStore(
            getEnv("PLANDEV_DB", "plandev"),
            getEnv("PLANDEV_DB_HOST", getEnv("AERIE_DB_HOST", "postgres")),
            Integer.parseInt(getEnv("PLANDEV_DB_PORT", getEnv("AERIE_DB_PORT", "5432"))),
            getEnv("SCHEDULER_DB_USER", ""),
            getEnv("SCHEDULER_DB_PASSWORD", ""),
            Optional.ofNullable(System.getenv("PLANDEV_DB_SSL_MODE")),
            Optional.ofNullable(System.getenv("PLANDEV_DB_SSL_ROOT_CERT"))
        ),
        URI.create(getEnv("MERLIN_GRAPHQL_URL", "http://localhost:8080/v1/graphql")),
        Path.of(getEnv("MERLIN_LOCAL_STORE", "/usr/src/app/merlin_file_store")),
        PlanOutputMode.valueOf((getEnv("SCHEDULER_OUTPUT_MODE", "CreateNewOutputPlan"))),
        getEnv("HASURA_GRAPHQL_ADMIN_SECRET", ""),
        maxNbCachedSimulationEngine
    );
  }
}
