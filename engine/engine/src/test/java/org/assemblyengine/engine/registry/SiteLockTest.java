package org.assemblyengine.engine.registry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.SortedMap;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins the lock as a command that adds to it reads and writes it: the exact text of a lock, and
/// the registry's refusal of a lock it cannot read.
class SiteLockTest {
  private static final Fingerprint FIRST = Fingerprint.of("first".getBytes(StandardCharsets.UTF_8));
  private static final Fingerprint SECOND =
      Fingerprint.of("second".getBytes(StandardCharsets.UTF_8));

  @TempDir Path site;

  private static SortedMap<String, Fingerprint> locked() {
    return new TreeMap<>(CodePointOrder.INSTANCE);
  }

  @Test
  void aLockWithNothingLockedIsTwoEmptyObjects() {
    assertEquals(
        "{\n  \"components\": {},\n  \"libraries\": {}\n}\n",
        new String(SiteLock.text(locked(), locked()), StandardCharsets.UTF_8));
  }

  // The members are in the order of the map, one to a line, with a comma after all but the last.
  @Test
  void aLockWritesEachMemberOnALineInTheOrderOfItsMap() {
    var components = locked();
    components.put("example.b", SECOND);
    components.put("example.a", FIRST);
    var libraries = locked();
    libraries.put("example.lib", SECOND);

    assertEquals(
        "{\n"
            + "  \"components\": {\n"
            + "    \"example.a\": \""
            + FIRST
            + "\",\n"
            + "    \"example.b\": \""
            + SECOND
            + "\"\n"
            + "  },\n"
            + "  \"libraries\": {\n"
            + "    \"example.lib\": \""
            + SECOND
            + "\"\n"
            + "  }\n"
            + "}\n",
        new String(SiteLock.text(components, libraries), StandardCharsets.UTF_8));
  }

  @Test
  void aSiteWithNoLockHasAnEmptyOneAndNoBytes() throws IOException {
    var read = (Outcome.Done<SiteLock.Present>) SiteLock.read(site);

    assertTrue(read.value().components().isEmpty());
    assertTrue(read.value().libraries().isEmpty());
    assertEquals(Optional.empty(), read.value().bytes());
  }

  @Test
  void aLockIsReadWithItsExactBytes() throws IOException {
    byte[] text = SiteLock.text(withOne(), locked());
    Files.write(site.resolve("ae.lock"), text);

    var read = (Outcome.Done<SiteLock.Present>) SiteLock.read(site);

    assertEquals(FIRST, read.value().components().get("example.a"));
    assertEquals(1, read.value().components().size());
    assertEquals(Optional.of(text).map(String::new), read.value().bytes().map(String::new));
  }

  private static SortedMap<String, Fingerprint> withOne() {
    var components = locked();
    components.put("example.a", FIRST);
    return components;
  }

  // The finding is the one a load gives, placed at the lock.
  @Test
  void aLockThatIsNotAValueIsRefusedAtTheLock() throws IOException {
    Files.writeString(site.resolve("ae.lock"), "not json");

    var refused = (Outcome.Refused<SiteLock.Present>) SiteLock.read(site);

    Finding finding = refused.findings().getFirst();
    assertEquals("AE8005", finding.code().text());
    assertEquals(Cause.NOT_A_VALUE, finding.cause());
    assertEquals(new Place.WholeFile("ae.lock"), finding.place());
  }

  @Test
  void aLockOfTheWrongShapeIsRefusedAsInvalidMembers() throws IOException {
    Files.writeString(site.resolve("ae.lock"), "{\"components\": {}}");

    var refused = (Outcome.Refused<SiteLock.Present>) SiteLock.read(site);

    assertEquals(Cause.INVALID_MEMBERS, refused.findings().getFirst().cause());
  }

  @Test
  void aComponentIdIsLowercaseNamesJoinedByDots() {
    assertTrue(SiteLock.isComponentId("example.transport_2"));
    assertTrue(SiteLock.isComponentId("example"));
    for (String text :
        new String[] {"", "Example", "example.", ".example", "1example", "a-b", "a..b"}) {
      assertEquals(false, SiteLock.isComponentId(text), text);
    }
  }
}
