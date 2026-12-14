package org.assemblyengine.engine.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.reader.Refusal;
import org.assemblyengine.sync.protocol.Parsed;
import org.assemblyengine.sync.protocol.Snapshot;
import org.junit.jupiter.api.Test;

/// Pins the reader of stored files on cases the conformance fixtures do not cover: a snapshot of
/// more chunks than one answer holds, the order in which the stages refuse, and the registry rules
/// that only the schema states.
class StoreReaderTest {
  private static final String UNGENERATED = "\"status\":\"ungenerated\"";
  private static final int NO_SWAP = -1;

  @Test
  void countsLargeRunTotalsWithoutOverflow() {
    String prefix =
        "{\"box\":{\"count_x\":1,\"count_z\":1,\"cx\":0,\"cz\":0},\"chunks\":[{\"chunk\":[0,0],\"palette\":[{\"block\":\"minecraft:air\",\"properties\":{}},{\"block\":\"minecraft:stone\",\"properties\":{}}],\"runs\":[0,9223372036854775807,1,";
    String suffix =
        "],\"status\":\"ok\"}],\"dimension\":\"minecraft:overworld\",\"height\":36028797018963968,\"min_y\":0,\"tick\":0}";

    assertInstanceOf(Reading.Accepted.class, read(bytes(prefix + "1" + suffix)));
    assertEquals(Cause.INVALID_CHUNKS, refused(read(bytes(prefix + "2" + suffix))).cause());
  }

  @Test
  void theDigestOfNullIsTheFingerprintTheContractGives() {
    String digest = StoreReader.digest(bytes("null"));

    assertEquals("74234e98afe7498fb5daf1f36ac2d78acc339464f950703b8c019892f982b90b", digest);
  }

  @Test
  void readsAStoredSnapshotOfMoreChunksThanOneAnswerHolds() {
    // The snapshot schema states no maximum for chunks, so 2,112 by 3 chunks is a stored snapshot,
    // though the protocol model of an answer refuses it.
    byte[] file = bytes(snapshotOf(2112, 3, NO_SWAP));

    assertInstanceOf(Reading.Accepted.class, read(file));
    assertInstanceOf(Parsed.Invalid.class, Snapshot.read(file));
  }

  @Test
  void refusesAChunkOutOfItsPlaceInTheOrderOfALargeSnapshot() {
    // The chunk at index 3000 is listed with the x of the chunk after it.
    byte[] file = bytes(snapshotOf(2112, 3, 3000));

    assertEquals(Cause.INVALID_CHUNKS, refused(read(file)).cause());
  }

  @Test
  void refusesAFileNamedByAnotherDigestBeforeCheckingItsSchema() {
    byte[] file = bytes("{}");

    Reading<String> reading = StoreReader.read(StoredKind.SNAPSHOT, "snapshot.json", file);

    assertEquals(Cause.MISNAMED, refused(reading).cause());
  }

  @Test
  void refusesAFileThatIsNotCanonicalBeforeLookingAtItsName() {
    Reading<String> reading = StoreReader.read(StoredKind.REGISTRY, "x.json", bytes("{} "));

    assertEquals(Cause.NOT_CANONICAL, refused(reading).cause());
  }

  @Test
  void refusesAChunkRuleOnlyAfterTheSchemaHolds() {
    // The first chunk is out of order, and the second has a status the schema lacks: the schema
    // stage is checked before the chunk rules.
    String file =
        "{\"box\":{\"count_x\":2,\"count_z\":1,\"cx\":0,\"cz\":0},\"chunks\":[{\"chunk\":[1,0],"
            + UNGENERATED
            + "},{\"chunk\":[0,0],\"status\":\"missing\"}],\"dimension\":\"minecraft:overworld\","
            + "\"height\":16,\"min_y\":0,\"tick\":0}";

    assertEquals(Cause.INVALID_MEMBERS, refused(read(bytes(file))).cause());
  }

  @Test
  void reportsTheFirstChunkViolationAfterCheckingAllChunks() {
    String file =
        "{\"box\":{\"count_x\":2,\"count_z\":1,\"cx\":0,\"cz\":0},\"chunks\":[{\"chunk\":[1,0],"
            + UNGENERATED
            + "}],\"dimension\":\"minecraft:overworld\",\"height\":16,\"min_y\":0,\"tick\":0}";

    var refused = refused(read(bytes(file)));

    assertEquals(Cause.INVALID_CHUNKS, refused.cause());
    assertEquals("/chunks must hold every chunk of the box once", refused.reason());
  }

  @Test
  void reportsTheFirstWrongPositionAcrossChunks() {
    String file =
        "{\"box\":{\"count_x\":2,\"count_z\":1,\"cx\":0,\"cz\":0},\"chunks\":["
            + "{\"chunk\":[1,0],"
            + UNGENERATED
            + "},{\"chunk\":[0,0],"
            + UNGENERATED
            + "}],\"dimension\":\"minecraft:overworld\",\"height\":16,\"min_y\":0,\"tick\":0}";

    var refusal = refused(read(bytes(file)));

    assertEquals(Cause.INVALID_CHUNKS, refusal.cause());
    assertEquals(
        "/chunks/0/chunk must be the chunk of the box at this place in the order",
        refusal.reason());
  }

  @Test
  void checksLaterSchemaAfterAnEarlierRunViolation() {
    String file =
        "{\"box\":{\"count_x\":2,\"count_z\":1,\"cx\":0,\"cz\":0},\"chunks\":["
            + "{\"chunk\":[0,0],\"palette\":[{\"block\":\"minecraft:stone\",\"properties\":{}}],"
            + "\"runs\":[0,4096,0],\"status\":\"ok\"},{\"chunk\":[1,0],\"status\":\"missing\"}],"
            + "\"dimension\":\"minecraft:overworld\",\"height\":16,\"min_y\":0,\"tick\":0}";

    var refused = refused(read(bytes(file)));

    assertEquals(Cause.INVALID_MEMBERS, refused.cause());
    assertEquals(
        "/chunks/1/status must be ok, ungenerated, unreadable or unsafe", refused.reason());
  }

  @Test
  void acceptsARegistryDefaultThatIsNotAValueOfItsPropertyBecauseTheSchemaStatesNoSuchRule() {
    // Only the schema is checked, and it cannot say a default is one of the property's values.
    byte[] file =
        bytes(
            registryWith("{\"default\":{\"axis\":\"w\"},\"properties\":{\"axis\":[\"x\",\"y\"]}}"));

    assertInstanceOf(Reading.Accepted.class, readRegistry(file));
  }

  @Test
  void refusesAPropertyWithOneValueOrARepeatedValue() {
    byte[] one =
        bytes(registryWith("{\"default\":{\"axis\":\"x\"},\"properties\":{\"axis\":[\"x\"]}}"));
    byte[] repeated =
        bytes(
            registryWith("{\"default\":{\"axis\":\"x\"},\"properties\":{\"axis\":[\"x\",\"x\"]}}"));

    assertEquals(Cause.INVALID_MEMBERS, refused(readRegistry(one)).cause());
    assertEquals(Cause.INVALID_MEMBERS, refused(readRegistry(repeated)).cause());
  }

  @Test
  void acceptsSturdyRulesAndRefusesOnesThatBreakTheSchema() {
    String states = "{\"default\":{},\"properties\":{}}";
    assertInstanceOf(
        Reading.Accepted.class,
        readRegistry(
            bytes(registryWithSturdy(states, "[{\"faces\":[\"down\",\"up\"],\"when\":{}}]"))));

    for (String broken :
        List.of(
            "[]",
            "[{\"faces\":[],\"when\":{}}]",
            "[{\"faces\":[\"up\",\"up\"],\"when\":{}}]",
            "[{\"faces\":[\"above\"],\"when\":{}}]",
            "[{\"faces\":[\"up\"]}]",
            "[{\"direction\":\"up\",\"when\":{}}]")) {
      assertEquals(
          Cause.INVALID_MEMBERS,
          refused(readRegistry(bytes(registryWithSturdy(states, broken)))).cause(),
          broken);
    }
  }

  @Test
  void acceptsAReplaceableTraitThatIsTrueAndRefusesOtherValues() {
    acceptsAFlagThatIsTrueAndRefusesOtherValues("replaceable");
  }

  @Test
  void acceptsAConnectionExceptionTraitThatIsTrueAndRefusesOtherValues() {
    acceptsAFlagThatIsTrueAndRefusesOtherValues("connection_exception");
  }

  private void acceptsAFlagThatIsTrueAndRefusesOtherValues(String flag) {
    String states = "{\"default\":{},\"properties\":{}}";
    assertInstanceOf(
        Reading.Accepted.class, readRegistry(bytes(registryWithFlag(states, flag, "true"))));

    for (String broken : List.of("false", "\"true\"", "1", "null")) {
      assertEquals(
          Cause.INVALID_MEMBERS,
          refused(readRegistry(bytes(registryWithFlag(states, flag, broken)))).cause(),
          broken);
    }
  }

  @Test
  void refusesABlockIdThatIsNotAResourceLocation() {
    String file =
        "{\"blocks\":{\"Stone\":{\"mod\":\"minecraft\",\"states\":{\"default\":{},\"properties\":{}},"
            + "\"traits\":{\"block_entity\":false}}},\"game\":\"1.20.1\",\"mods\":{\"minecraft\":\"1.20.1\"}}";

    assertEquals(Cause.INVALID_MEMBERS, refused(readRegistry(bytes(file))).cause());
  }

  private static Refusal refused(Reading<String> reading) {
    return assertInstanceOf(Reading.Refused.class, reading).refusal();
  }

  private static Reading<String> read(byte[] file) {
    return StoreReader.read(
        StoredKind.SNAPSHOT, StoredKind.SNAPSHOT.fileName(StoreReader.digest(file)), file);
  }

  private static Reading<String> readRegistry(byte[] file) {
    return StoreReader.read(
        StoredKind.REGISTRY, StoredKind.REGISTRY.fileName(StoreReader.digest(file)), file);
  }

  // A canonical registry dump with one block whose states are given.
  private static String registryWith(String states) {
    return "{\"blocks\":{\"minecraft:log\":{\"mod\":\"minecraft\",\"states\":"
        + states
        + ",\"traits\":{\"block_entity\":false}}},\"game\":\"1.20.1\",\"mods\":{\"minecraft\":\"1.20.1\"}}";
  }

  // A canonical registry dump with one block whose states and `sturdy` trait are given.
  private static String registryWithSturdy(String states, String sturdy) {
    return "{\"blocks\":{\"minecraft:log\":{\"mod\":\"minecraft\",\"states\":"
        + states
        + ",\"traits\":{\"block_entity\":false,\"sturdy\":"
        + sturdy
        + "}}},\"game\":\"1.20.1\",\"mods\":{\"minecraft\":\"1.20.1\"}}";
  }

  // A canonical registry dump with one block whose states and flag trait are given.
  private static String registryWithFlag(String states, String flag, String value) {
    return "{\"blocks\":{\"minecraft:log\":{\"mod\":\"minecraft\",\"states\":"
        + states
        + ",\"traits\":{\"block_entity\":false,\""
        + flag
        + "\":"
        + value
        + "}}},\"game\":\"1.20.1\",\"mods\":{\"minecraft\":\"1.20.1\"}}";
  }

  // A canonical snapshot of countX by countZ chunks, all ungenerated, ascending by cz and then cx.
  // When `swapAt` is not negative, the chunk at that index names the x of the chunk after it.
  private static String snapshotOf(int countX, int countZ, int swapAt) {
    var chunks = new StringBuilder();
    for (int i = 0; i < countX * countZ; i++) {
      int x = i % countX + (i == swapAt ? 1 : 0);
      if (i > 0) {
        chunks.append(',');
      }
      chunks
          .append("{\"chunk\":[")
          .append(x)
          .append(',')
          .append(i / countX)
          .append("],")
          .append(UNGENERATED)
          .append('}');
    }

    return "{\"box\":{\"count_x\":"
        + countX
        + ",\"count_z\":"
        + countZ
        + ",\"cx\":0,\"cz\":0},\"chunks\":["
        + chunks
        + "],\"dimension\":\"minecraft:overworld\",\"height\":16,\"min_y\":0,\"tick\":0}";
  }

  private static byte[] bytes(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }
}
