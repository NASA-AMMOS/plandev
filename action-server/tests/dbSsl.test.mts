import assert from "assert";
import { chmodSync, copyFileSync, mkdtempSync, readFileSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import test from "node:test";
import dbSsl from "../src/utils/dbSsl.ts";
const { getDbSslConfig: getDbSslConfigForHost } = dbSsl;
const getDbSslConfig = (mode: string | undefined, root: string | undefined, host = "localhost") =>
  getDbSslConfigForHost(mode, root, host);

const fixtures = join(import.meta.dirname, "fixtures", "db-ssl");
const caPath = join(fixtures, "ca.pem");
const bundlePath = join(fixtures, "ca-bundle.pem");
const malformedPath = join(fixtures, "malformed.pem");
const scratch = mkdtempSync(join(tmpdir(), "db-ssl-"));

test("getDbSslConfig", async (t) => {
  await t.test("unset or empty values keep the node-postgres default (ssl key omitted)", () => {
    assert.strictEqual(getDbSslConfig(undefined, undefined), undefined);
    assert.strictEqual(getDbSslConfig("", ""), undefined);
    assert.strictEqual(getDbSslConfig("  ", undefined), undefined);
  });

  await t.test("disable turns TLS off", () => {
    assert.strictEqual(getDbSslConfig("disable", undefined), false);
  });

  await t.test("require encrypts without verifying the server certificate", () => {
    assert.deepStrictEqual(getDbSslConfig("require", undefined), { rejectUnauthorized: false });
    assert.deepStrictEqual(getDbSslConfig("require", caPath), { rejectUnauthorized: false });
  });

  await t.test("verify-ca verifies the chain but not the host name", () => {
    const ssl = getDbSslConfig("verify-ca", caPath);
    assert.ok(ssl);
    assert.strictEqual(ssl.rejectUnauthorized, true);
    assert.strictEqual((ssl.ca as string[]).length, 1);
    assert.strictEqual(typeof ssl.checkServerIdentity, "function");
    assert.strictEqual(ssl.checkServerIdentity?.("any-host", {} as never), undefined);
  });

  await t.test("verify-full verifies the chain and the host name", () => {
    const ssl = getDbSslConfig("verify-full", caPath);
    assert.ok(ssl);
    assert.strictEqual(ssl.rejectUnauthorized, true);
    assert.strictEqual((ssl.ca as string[]).length, 1);
    assert.strictEqual(typeof ssl.checkServerIdentity, "function");
    const ipSsl = getDbSslConfig("verify-full", caPath, "127.0.0.1");
    assert.ok(ipSsl);
    assert.strictEqual(ipSsl.checkServerIdentity?.("localhost", { subjectaltname: "IP Address:127.0.0.1" } as never), undefined);
    assert.ok(ipSsl.checkServerIdentity?.("localhost", { subjectaltname: "DNS:localhost" } as never));
  });

  await t.test("a CA bundle keeps every certificate", () => {
    const ssl = getDbSslConfig("verify-full", bundlePath);
    assert.ok(ssl);
    assert.strictEqual((ssl.ca as string[]).length, 2);
  });

  await t.test("rejects unsupported modes", () => {
    for (const mode of ["prefer", "allow", "no-verify", "VERIFY-FULL", "true"]) {
      assert.throws(() => getDbSslConfig(mode, undefined), /Unsupported PLANDEV_DB_SSL_MODE/);
    }
  });

  await t.test("rejects a root cert without a verifying mode", () => {
    assert.throws(() => getDbSslConfig(undefined, caPath), /PLANDEV_DB_SSL_MODE is not/);
    assert.throws(() => getDbSslConfig("disable", caPath), /"disable"/);
  });

  await t.test("verification modes require a root cert", () => {
    assert.throws(() => getDbSslConfig("verify-ca", undefined), /PLANDEV_DB_SSL_ROOT_CERT is not set/);
    assert.throws(() => getDbSslConfig("verify-full", ""), /PLANDEV_DB_SSL_ROOT_CERT is not set/);
  });

  await t.test("rejects missing, unreadable, empty and malformed root certs", () => {
    const empty = join(scratch, "empty.pem");
    const notPem = join(scratch, "not-pem.pem");
    writeFileSync(empty, "");
    writeFileSync(notPem, "not a certificate\n");

    assert.throws(() => getDbSslConfig("verify-full", join(scratch, "missing.pem")), /could not be read/);
    assert.throws(() => getDbSslConfig("verify-full", scratch), /could not be read: not a regular file/);
    assert.throws(() => getDbSslConfig("verify-full", empty), /does not contain a PEM certificate/);
    assert.throws(() => getDbSslConfig("verify-full", notPem), /does not contain a PEM certificate/);
    assert.throws(() => getDbSslConfig("verify-full", malformedPath), /contains an invalid certificate/);
    // A bad path is rejected even in require mode, rather than ignored.
    assert.throws(() => getDbSslConfig("require", join(scratch, "missing.pem")), /could not be read/);
  });

  await t.test("rejects incomplete certificates and other PEM blocks in a CA bundle", () => {
    const valid = readFileSync(caPath, "utf8");
    const invalid = join(scratch, "mixed-bundle.pem");
    for (const suffix of ["-----BEGIN CERTIFICATE-----\n", "-----BEGIN PRIVATE KEY-----\nAA==\n-----END PRIVATE KEY-----\n"]) {
      writeFileSync(invalid, `${valid}\n${suffix}`);
      assert.throws(() => getDbSslConfig("verify-full", invalid), /contains an invalid certificate/);
    }
  });

  await t.test("rejects an unreadable root cert", { skip: process.getuid?.() === 0 ? "root can read any file" : false }, () => {
    const unreadable = join(scratch, "unreadable.pem");
    copyFileSync(caPath, unreadable);
    chmodSync(unreadable, 0o000);
    assert.throws(() => getDbSslConfig("verify-full", unreadable), /could not be read/);
  });
});
