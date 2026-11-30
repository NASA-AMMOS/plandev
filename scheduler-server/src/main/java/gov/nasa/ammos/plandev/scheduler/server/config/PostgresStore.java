package gov.nasa.ammos.plandev.scheduler.server.config;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Connection settings for the PlanDev Postgres database.
 *
 * <p>{@code sslMode} and {@code sslRootCert} come from {@code PLANDEV_DB_SSL_MODE} and
 * {@code PLANDEV_DB_SSL_ROOT_CERT}. When both are empty no SSL properties are passed to the
 * driver, so the pgjdbc default behavior is unchanged. Invalid settings are rejected here so
 * that the service fails at startup instead of connecting with weaker settings than requested.
 */
public record PostgresStore(
    String database,
    String server,
    Integer port,
    String user,
    String password,
    Optional<String> sslMode,
    Optional<String> sslRootCert
) implements Store {
  /** Accepted values of {@code PLANDEV_DB_SSL_MODE}; these are the libpq/pgjdbc sslmode names. */
  public static final Set<String> SSL_MODES = Set.of("disable", "require", "verify-ca", "verify-full");

  public PostgresStore {
    Objects.requireNonNull(database);
    Objects.requireNonNull(server);
    Objects.requireNonNull(port);
    Objects.requireNonNull(user);
    Objects.requireNonNull(password);
    Objects.requireNonNull(sslMode);
    Objects.requireNonNull(sslRootCert);

    // Treat empty values (e.g. `PLANDEV_DB_SSL_MODE: ""` in a compose file) as unset.
    sslMode = sslMode.map(String::strip).filter(s -> !s.isEmpty());
    sslRootCert = sslRootCert.map(String::strip).filter(s -> !s.isEmpty());
    validateSsl(sslMode, sslRootCert);
  }

  /**
   * pgjdbc data source properties to apply through {@code HikariConfig#addDataSourceProperty}.
   * Empty when no SSL settings were provided.
   */
  public Map<String, String> sslDataSourceProperties() {
    final var properties = new LinkedHashMap<String, String>();
    sslMode.ifPresent(mode -> properties.put("sslMode", mode));
    sslRootCert.ifPresent(path -> properties.put("sslRootCert", path));
    return properties;
  }

  private static void validateSsl(final Optional<String> sslMode, final Optional<String> sslRootCert) {
    if (sslMode.isEmpty()) {
      if (sslRootCert.isPresent()) {
        throw new IllegalArgumentException(
            "PLANDEV_DB_SSL_ROOT_CERT is set but PLANDEV_DB_SSL_MODE is not. "
            + "Set PLANDEV_DB_SSL_MODE to verify-ca or verify-full to verify the server certificate.");
      }
      return;
    }

    final var mode = sslMode.get();
    if (!SSL_MODES.contains(mode)) {
      throw new IllegalArgumentException(
          "Unsupported PLANDEV_DB_SSL_MODE \"" + mode + "\". Expected one of: disable, require, verify-ca, verify-full.");
    }

    if (mode.equals("disable") && sslRootCert.isPresent()) {
      throw new IllegalArgumentException(
          "PLANDEV_DB_SSL_ROOT_CERT is set but PLANDEV_DB_SSL_MODE is \"disable\".");
    }

    if ((mode.equals("verify-ca") || mode.equals("verify-full")) && sslRootCert.isEmpty()) {
      throw new IllegalArgumentException(
          "PLANDEV_DB_SSL_MODE is \"" + mode + "\" but PLANDEV_DB_SSL_ROOT_CERT is not set.");
    }

    sslRootCert.ifPresent(PostgresStore::validateRootCert);
  }

  private static void validateRootCert(final String location) {
    final byte[] contents;
    try {
      final var path = Path.of(location);
      if (!Files.isRegularFile(path)) {
        throw new IllegalArgumentException(
            "PLANDEV_DB_SSL_ROOT_CERT \"" + location + "\" does not exist or is not a regular file.");
      }
      contents = Files.readAllBytes(path);
    } catch (final InvalidPathException | IOException | SecurityException e) {
      throw new IllegalArgumentException("PLANDEV_DB_SSL_ROOT_CERT \"" + location + "\" could not be read.", e);
    }

    if (!new String(contents, StandardCharsets.US_ASCII).contains("-----BEGIN CERTIFICATE-----")) {
      throw new IllegalArgumentException(
          "PLANDEV_DB_SSL_ROOT_CERT \"" + location + "\" does not contain a PEM certificate.");
    }
    try {
      final var certificates = CertificateFactory.getInstance("X.509")
          .generateCertificates(new ByteArrayInputStream(contents));
      if (certificates.isEmpty()) {
        throw new IllegalArgumentException(
            "PLANDEV_DB_SSL_ROOT_CERT \"" + location + "\" does not contain a PEM certificate.");
      }
    } catch (final CertificateException e) {
      throw new IllegalArgumentException(
          "PLANDEV_DB_SSL_ROOT_CERT \"" + location + "\" contains an invalid certificate.", e);
    }
  }
}
