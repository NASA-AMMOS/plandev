package gov.nasa.ammos.plandev.merlin.server;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import gov.nasa.ammos.plandev.merlin.server.config.AppConfiguration;
import gov.nasa.ammos.plandev.merlin.server.config.PostgresStore;
import gov.nasa.ammos.plandev.merlin.server.config.Store;
import gov.nasa.ammos.plandev.merlin.server.http.MerlinBindings;
import gov.nasa.ammos.plandev.merlin.server.remotes.ConstraintRepository;
import gov.nasa.ammos.plandev.merlin.server.remotes.MissionModelRepository;
import gov.nasa.ammos.plandev.merlin.server.remotes.PlanRepository;
import gov.nasa.ammos.plandev.merlin.server.remotes.ResultsCellRepository;
import gov.nasa.ammos.plandev.merlin.server.remotes.postgres.PostgresConstraintRepository;
import gov.nasa.ammos.plandev.merlin.server.remotes.postgres.PostgresMissionModelRepository;
import gov.nasa.ammos.plandev.merlin.server.services.ValidationWorker;
import gov.nasa.ammos.plandev.permissions.PermissionsService;
import gov.nasa.ammos.plandev.merlin.server.remotes.postgres.PostgresPlanRepository;
import gov.nasa.ammos.plandev.merlin.server.remotes.postgres.PostgresResultsCellRepository;
import gov.nasa.ammos.plandev.merlin.server.services.CachedSimulationService;
import gov.nasa.ammos.plandev.merlin.server.services.ConstraintAction;
import gov.nasa.ammos.plandev.merlin.server.services.ConstraintsDSLCompilationService;
import gov.nasa.ammos.plandev.merlin.server.services.GenerateConstraintsLibAction;
import gov.nasa.ammos.plandev.merlin.server.services.GetSimulationResultsAction;
import gov.nasa.ammos.plandev.merlin.server.services.LocalConstraintService;
import gov.nasa.ammos.plandev.merlin.server.services.LocalMissionModelService;
import gov.nasa.ammos.plandev.merlin.server.services.LocalPlanService;
import gov.nasa.ammos.plandev.merlin.server.services.TypescriptCodeGenerationServiceAdapter;
import gov.nasa.ammos.plandev.merlin.server.services.UnexpectedSubtypeError;
import gov.nasa.ammos.plandev.permissions.gql.GraphQLPermissionsService;
import io.javalin.Javalin;
import io.javalin.plugin.bundled.CorsPluginConfig;
import org.eclipse.jetty.server.LowResourceMonitor;
import org.eclipse.jetty.server.ServerConnector;
import org.eclipse.jetty.server.handler.StatisticsHandler;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Optional;

public final class AerieAppDriver {

  public static void main(final String[] args) {
    // Fetch application configuration properties.
    final var configuration = loadConfiguration();
    final var stores = loadStores(configuration);

    final var missionModelController = new LocalMissionModelService(
        configuration.merlinFileStore(),
        stores.missionModels(),
        configuration.untruePlanStart());

    if (configuration.enableContinuousValidationThread()) {
      final var validationWorker = new ValidationWorker(
          missionModelController,
          configuration.validationThreadPollingPeriod());
      final var thread = new Thread(validationWorker::workerLoop);
      thread.setDaemon(true);
      thread.start();
    }

    final var planController = new LocalPlanService(stores.plans());

    final var typescriptCodeGenerationService = new TypescriptCodeGenerationServiceAdapter(missionModelController, planController);

    final ConstraintsDSLCompilationService constraintsDSLCompilationService;
    try {
      constraintsDSLCompilationService = new ConstraintsDSLCompilationService(typescriptCodeGenerationService);
    } catch (IOException e) {
      throw new Error("Failed to start ConstraintsDSLCompilationService", e);
    }

    Runtime.getRuntime().addShutdownHook(new Thread(constraintsDSLCompilationService::close));

    // Assemble the core non-web object graph.
    final var simulationController = new CachedSimulationService(stores.results());
    final var simulationAction = new GetSimulationResultsAction(
        planController,
        simulationController
    );
    final var constraintService = new LocalConstraintService(
        stores.constraints()
    );
    final var constraintAction = new ConstraintAction(
      constraintsDSLCompilationService,
      constraintService,
      planController,
      simulationController
    );
    final var generateConstraintsLibAction = new GenerateConstraintsLibAction(typescriptCodeGenerationService);
    final var permissionsService = new PermissionsService(
        new GraphQLPermissionsService(configuration.hasuraGraphqlURI(), configuration.hasuraGraphQlAdminSecret()));
    final var merlinBindings = new MerlinBindings(
        missionModelController,
        planController,
        simulationAction,
        generateConstraintsLibAction,
        constraintAction,
        permissionsService
    );

    // Create two Javalin instances: a private one for Hasura to communicate with and a public one for the health check
    final Javalin merlinServer;
    final Javalin healthCheckServer;

    // Configure the Javalin instances
    healthCheckServer = Javalin.create(config -> {
      config.bundledPlugins.enableCors(cors -> cors.addRule(CorsPluginConfig.CorsRule::anyHost));
      config.router.ignoreTrailingSlashes = true;
      config.router.caseInsensitiveRoutes = true;
      config.startup.showJavalinBanner = false;

      // Set up the health check routes
      config.routes.get("", ctx -> ctx.status(200));
      config.routes.get("health", ctx -> ctx.status(200));
    });

    merlinServer = Javalin.create(config -> {
      config.concurrency.useVirtualThreads = true;

      config.startup.showJavalinBanner = false;
      if (configuration.enableJavalinDevLogging()) config.bundledPlugins.enableDevLogging();
      config.registerPlugin(merlinBindings);

      // Configure the Jetty HTTP server.
      config.jetty.modifyServer(server -> {
        // Create an internal connector to speak within the docker network
        final var hasuraConnector = new ServerConnector(server);
        //set idle timeout to be equal to the idle timeout of hasura
        hasuraConnector.setIdleTimeout(180000);
        hasuraConnector.setPort(configuration.httpPort());
        hasuraConnector.setName("hasura");

        server.addConnector(hasuraConnector);

        // Finish configuring Jetty Server
        server.addBean(new LowResourceMonitor(server));
        server.insertHandler(new StatisticsHandler());
      });

      // Tie the health checker into the merlin server health
      config.events.serverStarted(() -> healthCheckServer.start(8080));
      config.events.serverStopping(healthCheckServer::stop);
    });

    // Start the HTTP server. Port is unspecified to avoid overriding the Jetty configuration
    merlinServer.start();

    // Ensure both servers are shut down when the JVM exits
    Runtime.getRuntime().addShutdownHook(new Thread(merlinServer::stop));
    Runtime.getRuntime().addShutdownHook(new Thread(healthCheckServer::stop));
  }

  private record Stores (
      PlanRepository plans,
      MissionModelRepository missionModels,
      ResultsCellRepository results,
      ConstraintRepository constraints
  ) {}

  private static Stores loadStores(final AppConfiguration config) {
    final var store = config.store();
    if (store instanceof PostgresStore c) {
      final var hikariConfig = new HikariConfig();
      hikariConfig.setDataSourceClassName("org.postgresql.ds.PGSimpleDataSource");
      hikariConfig.addDataSourceProperty("serverName", c.server());
      hikariConfig.addDataSourceProperty("portNumber", c.port());
      hikariConfig.addDataSourceProperty("databaseName", c.database());
      hikariConfig.addDataSourceProperty("applicationName", "Merlin Server");
      c.sslDataSourceProperties().forEach(hikariConfig::addDataSourceProperty);

      hikariConfig.setUsername(c.user());
      hikariConfig.setPassword(c.password());

      hikariConfig.setConnectionInitSql("set time zone 'UTC'");

      final var hikariDataSource = new HikariDataSource(hikariConfig);

      return new Stores(
          new PostgresPlanRepository(hikariDataSource, config.merlinFileStore()),
          new PostgresMissionModelRepository(hikariDataSource),
          new PostgresResultsCellRepository(hikariDataSource),
          new PostgresConstraintRepository(hikariDataSource));
    } else {
      throw new UnexpectedSubtypeError(Store.class, store);
    }
  }

  private static String getEnv(final String key, final String fallback) {
    final var env = System.getenv(key);
    return env == null ? fallback : env;
  }

  private static AppConfiguration loadConfiguration() {
    final var logger = LoggerFactory.getLogger(AerieAppDriver.class);
    return new AppConfiguration(
        Integer.parseInt(getEnv("MERLIN_PORT", "27183")),
        logger.isDebugEnabled(),
        Path.of(getEnv("MERLIN_LOCAL_STORE", "/usr/src/app/merlin_file_store")),
        new PostgresStore(
            getEnv("PLANDEV_DB", "plandev"),
            getEnv("PLANDEV_DB_HOST", getEnv("AERIE_DB_HOST", "postgres")),
            Integer.parseInt(getEnv("PLANDEV_DB_PORT", getEnv("AERIE_DB_PORT", "5432"))),
            getEnv("MERLIN_DB_USER", ""),
            getEnv("MERLIN_DB_PASSWORD", ""),
            Optional.ofNullable(System.getenv("PLANDEV_DB_SSL_MODE")),
            Optional.ofNullable(System.getenv("PLANDEV_DB_SSL_ROOT_CERT"))
        ),
        Instant.parse(getEnv("UNTRUE_PLAN_START", "")),
        URI.create(getEnv("HASURA_GRAPHQL_URL", "http://localhost:8080/v1/graphql")),
        getEnv("HASURA_GRAPHQL_ADMIN_SECRET", ""),
        Boolean.parseBoolean(getEnv("ENABLE_CONTINUOUS_VALIDATION_THREAD", "true")),
        Integer.parseInt(getEnv("VALIDATION_THREAD_POLLING_PERIOD", "500"))
    );
  }
}
