package org.assemblyengine.engine.index;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.engine.reader.Refusal;
import org.assemblyengine.engine.schema.Tree;
import org.junit.jupiter.api.Test;

/// Pins how a manifest is read from its JSON: the members it must have, and the order the reader
/// takes them in, since the first member that is wrong is the one a refusal names.
class IndexManifestTest {
  private static final String CHUNK = "minecraft/overworld/r.0.0/c.0.0.own";
  private static final String PRINT = "sha256:" + "0".repeat(64);
  private static final String ELEMENTS = "{\"a\":1}";
  private static final String ROLES =
      "{\"core:base\":{\"class\":\"body\",\"id\":1,\"scoped\":false}}";
  private static final String FILES = "{\"" + CHUNK + "\":\"" + PRINT + "\"}";
  private static final String COUNTER = "2";
  private static final String RECEIPT = "\"r-000000000001\"";

  // The manifest's members as canonical JSON, which has them in code point order of their names.
  private static String json(
      String elements,
      String files,
      String nextElement,
      String nextRole,
      String receipt,
      String roles) {
    return "{\"elements\":%s,\"files\":%s,\"next_element\":%s,\"next_role\":%s,\"receipt\":%s,\"roles\":%s}"
        .formatted(elements, files, nextElement, nextRole, receipt, roles);
  }

  private static JsonValue value(String json) {
    byte[] bytes = json.getBytes(StandardCharsets.UTF_8);

    return assertInstanceOf(ReadResult.Accepted.class, CanonicalJson.read(bytes)).value();
  }

  private static String reasonOf(String json) {
    JsonValue value = value(json);

    return assertThrows(Abort.class, () -> IndexManifest.parse(tree(value))).refusal().reason();
  }

  private static Tree tree(JsonValue value) {
    return Tree.of(value, Cause.INVALID_MEMBERS, "", "index/manifest.json");
  }

  private static String rolesOf(String role) {
    return "{\"core:base\":" + role + "}";
  }

  @Test
  void refusesNoncanonicalRunningWater() {
    for (String value : List.of("false", "1", "null")) {
      String roles =
          rolesOf("{\"class\":\"body\",\"id\":1,\"running_water\":" + value + ",\"scoped\":false}");
      String reason = reasonOf(json(ELEMENTS, FILES, COUNTER, COUNTER, RECEIPT, roles));
      assertTrue(reason.contains("/roles/core:base/running_water"), reason);
    }
  }

  @Test
  void readsTheMembersOfAManifest() {
    var manifest =
        IndexManifest.parse(tree(value(json(ELEMENTS, FILES, COUNTER, "2", RECEIPT, ROLES))));

    assertEquals(
        new IndexManifest(
            new TreeMap<>(Map.of("a", 1)),
            new TreeMap<>(Map.of("core:base", new IndexManifest.Role("body", 1, false))),
            2,
            2,
            new TreeMap<>(Map.of(CHUNK, PRINT)),
            "r-000000000001"),
        manifest);
  }

  @Test
  void keepsTheContextOfTheFirstRefusal() {
    Abort abort =
        assertThrows(
            Abort.class,
            () ->
                IndexManifest.parse(
                    Tree.of(
                        value(json("{\"A\":1}", FILES, COUNTER, COUNTER, "\"x\"", ROLES)),
                        Cause.INVALID_MEMBERS,
                        "the manifest",
                        "index/manifest.json")));

    Refusal refusal = abort.refusal();
    assertEquals(Cause.INVALID_MEMBERS, refusal.cause());
    assertEquals("the manifest /elements/A is not an element name", refusal.reason());
    assertEquals(Optional.of("index/manifest.json"), refusal.file());
  }

  @Test
  void readsTheElementsThenTheRolesThenTheFilesThenTheCountersThenTheReceipt() {
    String elements = "{\"A\":1}";
    String roles = rolesOf("{\"class\":\"nope\",\"id\":1,\"scoped\":false}");
    String files = "{\"x\":\"" + PRINT + "\"}";
    String nextElement = "0";
    String nextRole = "0";
    String receipt = "\"x\"";

    assertEquals(
        "/elements/A is not an element name",
        reasonOf(json(elements, files, nextElement, nextRole, receipt, roles)));

    elements = ELEMENTS;

    assertEquals(
        "/roles/core:base/class must be a spatial class",
        reasonOf(json(elements, files, nextElement, nextRole, receipt, roles)));

    roles = ROLES;

    assertEquals(
        "/files/x is not a chunk path",
        reasonOf(json(elements, files, nextElement, nextRole, receipt, roles)));

    files = FILES;

    assertEquals(
        "/next_element must be from 1 to 2147483647",
        reasonOf(json(elements, files, nextElement, nextRole, receipt, roles)));

    nextElement = COUNTER;

    assertEquals(
        "/next_role must be from 1 to 2147483647",
        reasonOf(json(elements, files, nextElement, nextRole, receipt, roles)));

    nextRole = COUNTER;

    assertEquals(
        "/receipt must be a receipt id",
        reasonOf(json(elements, files, nextElement, nextRole, receipt, roles)));
  }

  @Test
  void namesTheFirstMissingMemberInTheOrderTheSchemaListsThem() {
    String noFilesOrCounter =
        "{\"elements\":{},\"next_role\":1,\"receipt\":\"r-000000000001\",\"roles\":{}}";
    String noReceiptOrRoles = "{\"elements\":{},\"files\":{},\"next_element\":1,\"next_role\":1}";
    String extra =
        json("{}", "{}", "1", "1", RECEIPT, "{}").replace("\"files\"", "\"extra\":1,\"files\"");

    assertEquals("the file must have the member files", reasonOf(noFilesOrCounter));
    assertEquals("the file must have the member receipt", reasonOf(noReceiptOrRoles));
    assertEquals("/extra is not a member of its object", reasonOf(extra));
  }

  @Test
  void checksAnElementsNameBeforeItsIdAndTakesTheEntriesInOrder() {
    assertEquals(
        "/elements/A is not an element name",
        reasonOf(json("{\"A\":0}", FILES, COUNTER, COUNTER, RECEIPT, ROLES)));

    assertEquals(
        "/elements/a must be from 1 to 2147483646",
        reasonOf(json("{\"a\":0,\"b\":0}", FILES, COUNTER, COUNTER, RECEIPT, ROLES)));
    assertEquals(
        "/elements/b must be from 1 to 2147483646",
        reasonOf(json("{\"a\":1,\"b\":0}", FILES, COUNTER, COUNTER, RECEIPT, ROLES)));
  }

  @Test
  void checksEveryRoleNameBeforeTheMembersOfAnyRole() {
    String roles = "{\"core:aaa\":{\"class\":\"nope\",\"id\":1,\"scoped\":false},\"core:bbb!\":{}}";

    assertEquals(
        "/roles/core:bbb! must be a resource location of at most 256 characters as a key",
        reasonOf(json(ELEMENTS, FILES, COUNTER, COUNTER, RECEIPT, roles)));
  }

  @Test
  void readsARolesClassThenItsIdThenWhetherItIsScoped() {
    String noClass = rolesOf("{\"id\":1,\"scoped\":false}");
    String notAString = rolesOf("{\"class\":1,\"id\":0,\"scoped\":1}");
    String unknown = rolesOf("{\"class\":\"nope\",\"id\":0,\"scoped\":1}");
    String idOutOfRange = rolesOf("{\"class\":\"body\",\"id\":0,\"scoped\":1}");
    String notBoolean = rolesOf("{\"class\":\"body\",\"id\":1,\"scoped\":1}");

    assertEquals(
        "/roles/core:base must have the member class",
        reasonOf(json(ELEMENTS, FILES, COUNTER, COUNTER, RECEIPT, noClass)));
    assertEquals(
        "/roles/core:base/class must be a string",
        reasonOf(json(ELEMENTS, FILES, COUNTER, COUNTER, RECEIPT, notAString)));
    assertEquals(
        "/roles/core:base/class must be a spatial class",
        reasonOf(json(ELEMENTS, FILES, COUNTER, COUNTER, RECEIPT, unknown)));
    assertEquals(
        "/roles/core:base/id must be from 1 to 2147483646",
        reasonOf(json(ELEMENTS, FILES, COUNTER, COUNTER, RECEIPT, idOutOfRange)));
    assertEquals(
        "/roles/core:base/scoped must be a boolean",
        reasonOf(json(ELEMENTS, FILES, COUNTER, COUNTER, RECEIPT, notBoolean)));
  }

  @Test
  void readsEverySpatialClassOfTheKernel() {
    for (String spatialClass :
        List.of("earth", "envelope", "body", "surface", "overlay", "edge", "fixture")) {
      String roles = rolesOf("{\"class\":\"" + spatialClass + "\",\"id\":1,\"scoped\":true}");

      var manifest =
          IndexManifest.parse(tree(value(json(ELEMENTS, FILES, COUNTER, COUNTER, RECEIPT, roles))));

      assertEquals(
          new IndexManifest.Role(spatialClass, 1, true), manifest.roles().get("core:base"));
    }
  }

  @Test
  void checksAFilesPathBeforeItsFingerprint() {
    String files = "{\"x\":\"nope\"}";
    String badPrint = "{\"" + CHUNK + "\":\"nope\"}";

    assertEquals(
        "/files/x is not a chunk path",
        reasonOf(json(ELEMENTS, files, COUNTER, COUNTER, RECEIPT, ROLES)));
    assertEquals(
        "/files/minecraft~1overworld~1r.0.0~1c.0.0.own must be a fingerprint",
        reasonOf(json(ELEMENTS, badPrint, COUNTER, COUNTER, RECEIPT, ROLES)));
  }
}
