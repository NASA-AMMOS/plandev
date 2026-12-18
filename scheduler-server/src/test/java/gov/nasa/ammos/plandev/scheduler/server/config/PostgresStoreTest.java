package gov.nasa.ammos.plandev.scheduler.server.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class PostgresStoreTest {
  @TempDir
  Path tempDir;

  private static String fixture(final String name) throws URISyntaxException {
    return Path.of(PostgresStoreTest.class.getResource("/db-ssl/" + name).toURI()).toString();
  }

  private static PostgresStore store(final String sslMode, final String sslRootCert) {
    return new PostgresStore(
        "plandev", "postgres", 5432, "user", "password",
        Optional.ofNullable(sslMode), Optional.ofNullable(sslRootCert));
  }

  private static void assertRejected(final String sslMode, final String sslRootCert, final String message) {
    final var error = assertThrows(IllegalArgumentException.class, () -> store(sslMode, sslRootCert));
    assertTrue(error.getMessage().contains(message), error.getMessage());
    assertTrue(!error.getMessage().contains("password"), "error must not leak the database password");
  }

  @Test
  void unsetOrEmptyAddsNoDataSourceProperties() {
    assertEquals(Map.of(), store(null, null).sslDataSourceProperties());
    assertEquals(Map.of(), store("", " ").sslDataSourceProperties());
  }

  @Test
  void passesModeAndRootCertToPgjdbc() throws URISyntaxException {
    final var ca = fixture("ca.pem");
    assertEquals(Map.of("sslMode", "disable"), store("disable", null).sslDataSourceProperties());
    assertEquals(Map.of("sslMode", "require"), store("require", null).sslDataSourceProperties());
    assertEquals(Map.of("sslMode", "verify-ca", "sslRootCert", ca), store("verify-ca", ca).sslDataSourceProperties());
    assertEquals(Map.of("sslMode", "verify-full", "sslRootCert", ca), store(" verify-full ", ca).sslDataSourceProperties());
  }

  @Test
  void acceptsCertificateBundles() throws URISyntaxException {
    final var bundle = fixture("ca-bundle.pem");
    assertEquals(bundle, store("verify-full", bundle).sslDataSourceProperties().get("sslRootCert"));
  }

  @Test
  void rejectsUnsupportedModes() {
    for (final var mode : new String[] {"prefer", "allow", "no-verify", "VERIFY-FULL", "true"}) {
      assertRejected(mode, null, "Unsupported PLANDEV_DB_SSL_MODE");
    }
  }

  @Test
  void rejectsInconsistentSettings() throws URISyntaxException {
    final var ca = fixture("ca.pem");
    assertRejected(null, ca, "PLANDEV_DB_SSL_MODE is not");
    assertRejected("disable", ca, "\"disable\"");
    assertRejected("verify-ca", null, "PLANDEV_DB_SSL_ROOT_CERT is not set");
    assertRejected("verify-full", "", "PLANDEV_DB_SSL_ROOT_CERT is not set");
  }

  @Test
  void rejectsBadRootCertFiles() throws IOException, URISyntaxException {
    final var empty = Files.writeString(tempDir.resolve("empty.pem"), "");
    final var notPem = Files.writeString(tempDir.resolve("not-pem.pem"), "not a certificate\n");
    assertRejected("verify-full", tempDir.resolve("missing.pem").toString(), "does not exist");
    assertRejected("verify-full", tempDir.toString(), "does not exist or is not a regular file");
    assertRejected("verify-full", empty.toString(), "does not contain a PEM certificate");
    assertRejected("verify-full", notPem.toString(), "does not contain a PEM certificate");
    assertRejected("verify-full", fixture("malformed.pem"), "contains an invalid certificate");
    assertRejected("require", tempDir.resolve("missing.pem").toString(), "does not exist");
  }

  @Test
  void rejectsUnreadableRootCert() throws IOException, URISyntaxException {
    assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"), "needs POSIX permissions");
    assumeFalse("root".equals(System.getProperty("user.name")), "root can read any file");
    final var unreadable = Files.copy(Path.of(fixture("ca.pem")), tempDir.resolve("unreadable.pem"));
    Files.setPosixFilePermissions(unreadable, PosixFilePermissions.fromString("---------"));
    assertRejected("verify-full", unreadable.toString(), "could not be read");
  }
}
