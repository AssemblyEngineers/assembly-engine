package org.assemblyengine.engine.apply.fidelity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.plan.directory.BlockFamily;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.registry.Family;
import org.assemblyengine.engine.store.Servers;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Info;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.RegistryFixtures;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins how step 7 reads the record of a payload family that already has one. The family is the
/// chest the plan writes with a payload; its record is trusted when it is canonical JSON of the
/// record schema and holds the record key the family has now, so step 7 sends nothing and passes.
/// Any other file at the record's path refuses the plan with `invalid_record`. The reader folds
/// every way a record can be wrong into that one finding, so neither the member at fault nor the
/// order the members are read in shows; each rule of the schema and each part of the key still
/// refuses on its own.
class FidelityRecordTest {
  private static final String BLOCK = "minecraft:chest";
  private static final String PAYLOAD = "AQID";
  private static final String STATES = Fingerprint.of(new byte[] {1}).text();
  private static final String TRAITS = Fingerprint.of(new byte[] {2}).text();
  private static final String DECLARATION = Fingerprint.of(new byte[] {3}).text();
  private static final String REQUEST = Fingerprint.of(new byte[] {4}).text();
  private static final String OTHER = Fingerprint.of(new byte[] {5}).text();
  private static final String BEHAVIOR =
      "{\"mod\":\"minecraft\",\"states\":\"" + STATES + "\",\"version\":\"1.20.1\"}";
  private static final String CONTENT =
      "{\"block\":\"minecraft:chest\",\"payload\":\"AQID\",\"properties\":{}}";
  private static final String READBACK = "{\"content\":" + CONTENT + ",\"tick\":5}";
  private static final String RUN =
      "{\"finished_tick\":4,\"key\":\"k-1\",\"request\":\"" + REQUEST + "\"}";
  private static final String RECORD =
      "{\"behavior\":"
          + BEHAVIOR
          + ",\"block\":\""
          + BLOCK
          + "\",\"declaration\":\""
          + DECLARATION
          + "\",\"readback\":"
          + READBACK
          + ",\"run\":"
          + RUN
          + "}";

  @TempDir Path site;

  // A request that writes a chest with a payload.
  private static PlanReading.Request request() {
    var air = new Content.Plain("minecraft:air", Map.of());
    var chest =
        new Cell(new Position(0, 0, 0), air, new Content.WithPayload(BLOCK, Map.of(), PAYLOAD));
    var families = new TreeMap<String, BlockFamily>(CodePointOrder.INSTANCE);
    families.put(BLOCK, new BlockFamily(STATES, TRAITS));
    return new PlanReading.Request(
        "p-" + "0".repeat(64),
        "minecraft:overworld",
        new PlanReading.Origin("model", "snapshot"),
        new PlanReading.Declared(new TreeSet<>(), new TreeMap<>()),
        new PlanReading.PlanMetadata(families, List.of(), List.of()),
        OptionalInt.empty(),
        new PlanReading.Cells(List.of(List.of(chest)), List.of(), List.of(), Map.of(), Map.of()),
        List.of(),
        new PlanReading.Releases(List.of(), 0));
  }

  private static Registry registry() {
    var states = new Registry.States(Map.of(), Map.of());
    var family = RegistryFixtures.family(states, RegistryFixtures.blockEntity());
    return new Registry("1.20.1", Map.of("minecraft", "1.20.1"), Map.of(BLOCK, family));
  }

  private static List<Family> declared() {
    var origin = new Family.Origin("core:storage", "pack.jar");
    var declared = new Family.Declared("{}", DECLARATION);
    var writes =
        new Family.Writes(
            Optional.of(PAYLOAD), new Mask(List.of(), List.of(), List.of()), List.of(), List.of());
    var behavior = new Family.Behavior(new TreeMap<>(), Optional.empty(), Optional.empty(), false);
    return List.of(new Family(BLOCK, origin, declared, writes, behavior));
  }

  // The record path of the chest family, which its key gives.
  private Path recordPath() {
    var sample = new Content.WithPayload(BLOCK, Map.of(), PAYLOAD);
    var candidate =
        new Fidelity.Candidate(BLOCK, sample, "minecraft", "1.20.1", STATES, DECLARATION);
    return site.resolve(candidate.path());
  }

  // What step 7 gives a plan whose chest has this record, as the findings or `passed`. The server
  // is never asked: a record that is trusted leaves nothing to sample, and a record that is not
  // refuses the plan before any request.
  private List<String> run(byte[] record) throws IOException {
    Path path = recordPath();
    Files.createDirectories(path.getParent());
    Files.write(path, record);
    return outcome();
  }

  private List<String> outcome() throws IOException {
    var server = new Servers.Server(1, "sandbox-key", true, List.of("/home/m/site"));
    PlanReading.Request request = request();
    Outcome<Optional<Info>> outcome =
        Fidelity.run(site, request, server, registry(), request.metadata().families(), declared());
    if (outcome instanceof Outcome.Done<Optional<Info>> passed) {
      assertEquals(Optional.empty(), passed.value());
      return List.of("passed");
    }
    assertInstanceOf(Outcome.Refused.class, outcome);
    List<Finding> findings = ((Outcome.Refused<Optional<Info>>) outcome).findings();
    return findings.stream()
        .map(finding -> finding.code().text() + " " + finding.cause().text())
        .toList();
  }

  private List<String> run(String record) throws IOException {
    return run(record.getBytes(StandardCharsets.UTF_8));
  }

  // The record with the first occurrence of a part of it replaced.
  private static String changed(String part, String replacement) {
    assertNotEquals(-1, RECORD.indexOf(part), part);
    return RECORD.replace(part, replacement);
  }

  private void assertInvalid(String why, String record) throws IOException {
    assertEquals(List.of("AE6013 invalid_record"), run(record), why);
  }

  @Test
  void trustsTheRecordOfTheFamilyAndSendsNothing() throws IOException {
    assertEquals(List.of("passed"), run(RECORD));
  }

  @Test
  void trustsARecordWhoseContentHasNoPayloadOrProperties() throws IOException {
    String plain = "{\"block\":\"minecraft:chest\",\"properties\":{\"facing\":\"north\"}}";

    assertEquals(List.of("passed"), run(changed(CONTENT, plain)));
  }

  @Test
  void refusesBytesThatAreNotCanonicalJsonOfAnObject() throws IOException {
    assertInvalid("a trailing newline", RECORD + "\n");
    assertInvalid("spaces between members", RECORD.replace("\"block\":", "\"block\": "));
    assertInvalid(
        "members out of order", changed("{\"behavior\":", "{\"block\":\"x\",\"behavior\":"));
    assertInvalid("not JSON", "chest");
    assertInvalid("an array", "[]");
    assertInvalid("empty bytes", "");
  }

  @Test
  void refusesAnEntryThatIsNotARegularFile() throws IOException {
    Files.createDirectories(recordPath());

    assertEquals(List.of("AE6013 invalid_record"), outcome());
  }

  @Test
  void refusesASymbolicLinkToAValidRecord() throws IOException {
    Path target = site.resolve("record.json");
    Files.writeString(target, RECORD, StandardCharsets.UTF_8);
    Files.createDirectories(recordPath().getParent());
    Files.createSymbolicLink(recordPath(), target);

    assertEquals(List.of("AE6013 invalid_record"), outcome());
  }

  @Test
  void refusesARecordThatLacksAMemberOrHasAnotherOne() throws IOException {
    assertInvalid("no behavior", changed("\"behavior\":" + BEHAVIOR + ",", ""));
    assertInvalid("no block", changed("\"block\":\"" + BLOCK + "\",", ""));
    assertInvalid("no declaration", changed("\"declaration\":\"" + DECLARATION + "\",", ""));
    assertInvalid("no readback", changed("\"readback\":" + READBACK + ",", ""));
    assertInvalid("no run", changed(",\"run\":" + RUN, ""));
    assertInvalid("another member", changed("\"block\":", "\"extra\":1,\"block\":"));

    assertInvalid("no mod", changed("\"mod\":\"minecraft\",", ""));
    assertInvalid("no states", changed("\"states\":\"" + STATES + "\",", ""));
    assertInvalid("no version", changed(",\"version\":\"1.20.1\"", ""));
    assertInvalid("another behavior member", changed("\"mod\":", "\"extra\":1,\"mod\":"));

    assertInvalid("no content", changed("\"content\":" + CONTENT + ",", ""));
    assertInvalid("no tick", changed(",\"tick\":5", ""));
    assertInvalid("another readback member", changed("\"content\":", "\"extra\":1,\"content\":"));

    assertInvalid("no finished_tick", changed("\"finished_tick\":4,", ""));
    assertInvalid("no key", changed("\"key\":\"k-1\",", ""));
    assertInvalid("no request", changed(",\"request\":\"" + REQUEST + "\"", ""));
    assertInvalid(
        "another run member", changed("\"finished_tick\":", "\"extra\":1,\"finished_tick\":"));
  }

  @Test
  void refusesAMemberOfTheWrongKindOrForm() throws IOException {
    assertInvalid("an empty mod", changed("\"mod\":\"minecraft\"", "\"mod\":\"\""));
    assertInvalid("a mod that is not a string", changed("\"mod\":\"minecraft\"", "\"mod\":1"));
    assertInvalid("a states that is no fingerprint", changed(STATES, "sha256:0"));
    assertInvalid(
        "a version that is not a string", changed("\"version\":\"1.20.1\"", "\"version\":1"));

    assertInvalid(
        "a block that is no resource id",
        changed("\"block\":\"" + BLOCK + "\"", "\"block\":\"Chest\""));
    assertInvalid("a declaration that is no fingerprint", changed(DECLARATION, "sha256:0"));

    assertInvalid("a behavior that is not an object", changed(BEHAVIOR, "[]"));
    assertInvalid("a readback that is not an object", changed(READBACK, "[]"));
    assertInvalid("a run that is not an object", changed(RUN, "[]"));

    assertInvalid("a content that is not an object", changed(CONTENT, "[]"));
    assertInvalid(
        "a content of a block with a payload that is not a string", changed("\"AQID\"", "1"));

    assertInvalid("a negative tick", changed("\"tick\":5", "\"tick\":-1"));
    assertInvalid("a tick that is not an integer", changed("\"tick\":5", "\"tick\":\"5\""));
    assertInvalid(
        "a negative finished tick", changed("\"finished_tick\":4", "\"finished_tick\":-1"));

    assertInvalid("an empty key", changed("\"key\":\"k-1\"", "\"key\":\"\""));
    assertInvalid("a key with a space", changed("\"key\":\"k-1\"", "\"key\":\"k 1\""));
    assertInvalid(
        "a key too long", changed("\"key\":\"k-1\"", "\"key\":\"" + "k".repeat(129) + "\""));
    assertInvalid("a request that is no fingerprint", changed(REQUEST, "sha256:0"));
  }

  @Test
  void refusesAWellFormedRecordOfAnotherKey() throws IOException {
    assertInvalid("another mod", changed("\"mod\":\"minecraft\"", "\"mod\":\"other\""));
    assertInvalid("another states", changed(STATES, OTHER));
    assertInvalid("another version", changed("\"version\":\"1.20.1\"", "\"version\":\"1.20.2\""));
    assertInvalid(
        "another block", changed("\"block\":\"" + BLOCK + "\"", "\"block\":\"minecraft:barrel\""));
    assertInvalid("another declaration", changed(DECLARATION, OTHER));
  }

  @Test
  void leavesTheEvidenceOfARunOutOfTheKey() throws IOException {
    String another =
        RECORD
            .replace("\"tick\":5", "\"tick\":9")
            .replace("\"finished_tick\":4", "\"finished_tick\":8")
            .replace("\"key\":\"k-1\"", "\"key\":\"k-2\"")
            .replace(REQUEST, OTHER);

    assertEquals(List.of("passed"), run(another));
  }
}
