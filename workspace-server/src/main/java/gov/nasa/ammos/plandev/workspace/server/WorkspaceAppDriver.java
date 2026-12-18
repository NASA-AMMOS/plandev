package gov.nasa.ammos.plandev.workspace.server;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import gov.nasa.ammos.plandev.permissions.PermissionsService;
import gov.nasa.ammos.plandev.permissions.gql.GraphQLPermissionsService;
import gov.nasa.ammos.plandev.workspace.server.config.AppConfiguration;
import gov.nasa.ammos.plandev.workspace.server.config.PostgresStore;
import gov.nasa.ammos.plandev.workspace.server.config.Store;
import gov.nasa.ammos.plandev.workspace.server.config.UnexpectedSubtypeError;
import gov.nasa.ammos.plandev.workspace.server.postgres.WorkspacePostgresRepository;
import gov.nasa.ammos.plandev.workspace.server.types.RevisionNamingConvention;
import gov.nasa.ammos.plandev.workspace.server.versioning.WorkspaceGitService;
import io.javalin.Javalin;
import io.javalin.config.SizeUnit;
import org.eclipse.jetty.http.UriCompliance;
import org.eclipse.jetty.server.HttpConfiguration;
import org.eclipse.jetty.server.HttpConnectionFactory;
import org.eclipse.jetty.server.LowResourceMonitor;
import org.eclipse.jetty.server.ServerConnector;
import org.eclipse.jetty.server.handler.StatisticsHandler;
import org.slf4j.LoggerFactory;

import javax.json.Json;
import javax.json.JsonObject;
import java.io.StringReader;
import java.net.URI;
import java.nio.file.Path;
import java.util.Optional;

public final class WorkspaceAppDriver {
  public static void main(final String[] args) {
    // Fetch application configuration properties.
    final var configuration = loadConfiguration();
    final var stores = loadStores(configuration);

    // Assemble the core non-web object graph.
    final var permissionsService = new PermissionsService(
        new GraphQLPermissionsService(configuration.hasuraGraphqlURI(), configuration.hasuraAdminSecret()));
    final var workspaceBindings = new WorkspaceBindings(
        stores.jwt,
        stores.workspace,
        stores.history,
        permissionsService,
        configuration.hasuraAdminSecret(),
        configuration.convention()
    );

    // Create and Configure Javalin instance
    final var workspaceServer = Javalin.create(config -> {
      config.concurrency.useVirtualThreads = true;
      // Have Javalin generate Entity Tags automatically for endpoints that respond with a simple JSON object (like listFiles)
      // We have to generate them manually for endpoints that respond with an InputStream (such as getFile) (not supported by Javalin)
      config.http.generateEtags = true;
      config.startup.showJavalinBanner = false;
      if (configuration.enableJavalinDevLogging()) config.bundledPlugins.enableDevLogging();

      // Configure multipart files
      config.jetty.multipartConfig.cacheDirectory(System.getProperty("java.io.tmpdir", "/tmp")); //where to write files that exceed the in memory limit
      config.jetty.multipartConfig.maxFileSize(10/*0*/, SizeUnit.MB); //the maximum individual file size allowed
      config.jetty.multipartConfig.maxInMemoryFileSize(10, SizeUnit.MB); //the maximum file size to handle in memory
      config.jetty.multipartConfig.maxTotalRequestSize(1, SizeUnit.GB); //the maximum size of the entire multipart request

      config.bundledPlugins.enableCors(cors -> cors.addRule(it -> {
        it.anyHost();
        // Expose ETag so the browser client can read it cross-origin (not exposed by default).
        it.exposeHeader("ETag");
      }));

      // Register Server Bindings
      config.registerPlugin(workspaceBindings);

      // Clients may send a nested file path as a single encoded segment (e.g. "dir%2Ffile.txt").
      // Jetty 12 rejects encoded '/' by default; allow it so those requests reach the handlers.
      final var uriCompliance = UriCompliance.DEFAULT.with(
          "PLANDEV_WORKSPACE",
          UriCompliance.Violation.AMBIGUOUS_PATH_SEPARATOR);

      // Update Jetty Server
      config.jetty.modifyServer(server -> {
        final var httpConfig = new HttpConfiguration();
        httpConfig.setUriCompliance(uriCompliance);
        final var connector = new ServerConnector(server, new HttpConnectionFactory(httpConfig));
        // Set idle timeout to be equal to the idle timeout of Hasura (for consistency with other services)
        connector.setIdleTimeout(180000);
        connector.setPort(configuration.httpPort());

        // Finish configuring Jetty server
        server.addBean(new LowResourceMonitor(server));
        server.insertHandler(new StatisticsHandler());
        server.addConnector(connector);
      });
    });

    // Start the HTTP server.
    workspaceServer.start(configuration.httpPort());

    // Shutdown the server when the app exits
    Runtime.getRuntime().addShutdownHook(new Thread(workspaceServer::stop));
  }

  private record Stores (JWTService jwt, WorkspaceService workspace, WorkspaceGitService history) {}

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

      final var jwt = new JWTService(config.jwtSecret());
      final var repository = new WorkspacePostgresRepository(config.workspaceFileStore(), hikariDataSource);
      final var history = new WorkspaceGitService();
      final var workspace = new WorkspaceFileSystemService(repository, history);
      return new Stores(jwt, workspace, history);
    } else {
      throw new UnexpectedSubtypeError(Store.class, store);
    }
  }

  private static String getEnv(final String key, final String fallback) {
    final var env = System.getenv(key);
    return env == null ? fallback : env;
  }

  private static AppConfiguration loadConfiguration() {
    final var logger = LoggerFactory.getLogger(WorkspaceAppDriver.class);
    final var secretString = getEnv("HASURA_GRAPHQL_JWT_SECRET", "");
    final JsonObject jwtSecret;
    if (secretString.isBlank()) {
      jwtSecret = JsonObject.EMPTY_JSON_OBJECT;
    } else {
      try(final var reader = Json.createReader(new StringReader(secretString))) {
        jwtSecret = reader.readObject();
      }
    }

    return new AppConfiguration(
        Integer.parseInt(getEnv("WORKSPACE_PORT", "28000")),
        logger.isDebugEnabled(),
        Path.of(getEnv("WORKSPACE_STORE", "/usr/src/ws")),
        jwtSecret,
        URI.create(getEnv("HASURA_GRAPHQL_URL", "http://hasura:8080/v1/graphql")),
        getEnv("HASURA_GRAPHQL_ADMIN_SECRET", ""),
        new PostgresStore(
            getEnv("PLANDEV_DB", "plandev"),
            getEnv("PLANDEV_DB_HOST", getEnv("AERIE_DB_HOST", "postgres")),
            Integer.parseInt(getEnv("PLANDEV_DB_PORT", getEnv("AERIE_DB_PORT", "5432"))),
            getEnv("SEQUENCING_DB_USER", ""),
            getEnv("SEQUENCING_DB_PASSWORD", ""),
            Optional.ofNullable(System.getenv("PLANDEV_DB_SSL_MODE")),
            Optional.ofNullable(System.getenv("PLANDEV_DB_SSL_ROOT_CERT"))
        ),
        RevisionNamingConvention.parseConvention(getEnv("WORKSPACE_REVISION_NAMING_CONVENTION", "NUMERIC"))
    );
  }
}
