package org.assemblyengine.engine.registry;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.schema.Tree;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Which member of an `ae.lock` the read refuses first when it breaks the schema in two places. The
/// read ends at the first member that is wrong, so the order of the reads decides which fault a
/// file with several is refused for.
class LockReadOrderTest {
  @TempDir Path site;
  private static final String FINGERPRINT =
      "sha256:0000000000000000000000000000000000000000000000000000000000000000";

  @Test
  void absentLockIsEmpty() throws Exception {
    Reading<Lock> result = Lock.inspect(site).result();

    Lock lock =
        switch (result) {
          case Reading.Accepted<Lock> read -> read.value();
          case Reading.Refused<Lock> refused -> throw new AssertionError(refused.refusal());
        };

    assertEquals(Set.of(), lock.components().keySet());
    assertEquals(Set.of(), lock.libraries().keySet());
  }

  @Test
  void nonregularAndNonvalueLocksAreRefused() throws Exception {
    Files.createDirectory(site.resolve(Lock.FILE));

    assertEquals(
        Cause.NOT_A_VALUE,
        assertInstanceOf(Reading.Refused.class, Lock.inspect(site).result()).refusal().cause());

    Files.delete(site.resolve(Lock.FILE));
    Files.writeString(site.resolve(Lock.FILE), "not json", StandardCharsets.UTF_8);

    assertEquals(
        Cause.NOT_A_VALUE,
        assertInstanceOf(Reading.Refused.class, Lock.inspect(site).result()).refusal().cause());
  }

  @Test
  void schemaMismatchIsRefused() throws Exception {
    Files.writeString(site.resolve(Lock.FILE), "{}", StandardCharsets.UTF_8);

    assertEquals(
        Cause.INVALID_MEMBERS,
        assertInstanceOf(Reading.Refused.class, Lock.inspect(site).result()).refusal().cause());
  }

  @Test
  void retainsTheBytesOfARefusedLock() throws Exception {
    byte[] bytes = "{".getBytes(StandardCharsets.UTF_8);
    Files.write(site.resolve(Lock.FILE), bytes);
    var inspection = Lock.inspect(site);

    Files.writeString(site.resolve(Lock.FILE), "changed");
    inspection.bytes().orElseThrow()[0] = 0;

    assertInstanceOf(Reading.Refused.class, inspection.result());
    assertArrayEquals(bytes, inspection.bytes().orElseThrow());
  }

  @Test
  void registryInspectionRetainsARefusedLock() throws Exception {
    byte[] bytes = "{".getBytes(StandardCharsets.UTF_8);
    Files.write(site.resolve(Lock.FILE), bytes);

    var inspection = ComponentRegistry.inspect(site);

    assertInstanceOf(org.assemblyengine.engine.core.Outcome.Refused.class, inspection.outcome());
    assertArrayEquals(bytes, inspection.lockBytes().orElseThrow());
  }

  @Test
  void schemaRefusalCarriesTheFirstMismatch() throws Exception {
    Files.writeString(
        site.resolve(Lock.FILE), "{\"components\":5,\"libraries\":5}", StandardCharsets.UTF_8);

    var refused = assertInstanceOf(Reading.Refused.class, Lock.inspect(site).result());
    assertEquals("ae.lock /components must be an object", refused.refusal().reason());
    assertEquals(Cause.INVALID_MEMBERS, refused.refusal().cause());
  }

  @Test
  void aMemberOutsideTheLockIsRefusedBeforeAnyMemberIsRead() {
    assertEquals(
        "/extra is not a member of its object",
        reason("{\"components\": 5, \"extra\": 1, \"libraries\": 5}"));
  }

  @Test
  void aMissingMemberIsRefusedBeforeAnyMemberIsRead() {
    assertEquals("the file must have the member libraries", reason("{\"components\": 5}"));
  }

  @Test
  void componentsAreReadBeforeLibraries() {
    assertEquals("/components must be an object", reason("{\"components\": 5, \"libraries\": 5}"));
  }

  @Test
  void aFaultInTheComponentsIsRefusedBeforeOneInTheLibraries() {
    String json =
        "{\"components\": {\"a.b\": \"nope\"}, \"libraries\": {\"C\": \"" + FINGERPRINT + "\"}}";

    assertEquals("/components/a.b must be a fingerprint", reason(json));
  }

  @Test
  void aLibraryIsReadWhenTheComponentsKeepTheSchema() {
    String json = "{\"components\": {}, \"libraries\": {\"C\": \"" + FINGERPRINT + "\"}}";

    assertEquals("/libraries/C must be a component id or a library id as a key", reason(json));
  }

  // The id is checked before the fingerprint it locks.
  @Test
  void anIdIsCheckedBeforeItsFingerprint() {
    assertEquals(
        "/components/Bad must be a component id or a library id as a key",
        reason("{\"components\": {\"Bad\": \"nope\"}, \"libraries\": {}}"));
  }

  @Test
  void entriesAreReadInTheOrderOfTheirIds() {
    String json = "{\"components\": {\"a\": \"nope\", \"b\": \"nope\"}, \"libraries\": {}}";

    assertEquals("/components/a must be a fingerprint", reason(json));
  }

  @Test
  void aFingerprintIsASha256Digest() {
    assertEquals(
        "/components/a must be a fingerprint",
        reason("{\"components\": {\"a\": \"sha256:00\"}, \"libraries\": {}}"));
  }

  @Test
  void aLockThatKeepsTheSchemaIsRead() {
    String json =
        "{\"components\": {\"a.b\": \""
            + FINGERPRINT
            + "\"}, \"libraries\": {\"c\": \""
            + FINGERPRINT
            + "\"}}";

    Lock lock = Lock.parse(tree(json));

    assertEquals(Set.of("a.b"), lock.components().keySet());
    assertEquals(Set.of("c"), lock.libraries().keySet());
  }

  /// Why the schema refuses the lock.
  private static String reason(String json) {
    Tree root = tree(json);
    return assertThrows(Abort.class, () -> Lock.parse(root)).refusal().reason().substring(8);
  }

  private static Tree tree(String json) {
    var read =
        assertInstanceOf(
            ReadResult.Accepted.class,
            CanonicalJson.readValue(json.getBytes(StandardCharsets.UTF_8)));
    return Tree.of(read.value(), Cause.INVALID_MEMBERS, Lock.FILE);
  }
}
