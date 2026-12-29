package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.plan.element.SolvedData;
import org.junit.jupiter.api.Test;

/// Checks framing, structural refusal and the independent authoring payload.
class SolvedDataTest {
  private static final byte[] CONTEXT =
      bytes(
          "{\"bounds\":[[0,0,0],[1,1,1]],\"groups\":[],\"member\":\"solved\",\"protections\":[]}");
  private static final int FRAME_HEADER_BYTES = 8;
  private static final int FRAME_LENGTH_OFFSET = 9;
  private static final int FRAME_LENGTH_BYTES = 4;
  private static final int INVALID_NEGATIVE_CONTEXT_LENGTH = -1;
  private static final int TRUNCATION_LENGTH_INCREMENT = 1;
  private static final byte FRAME_VERSION = 1;
  private static final byte PAYLOAD_FIRST_BYTE = 9;
  private static final String DEFAULT_GROUPS =
      "[[\"fixture.test\",\"routes\",true,[[\"grade\",\"NUMBER\",\"OPTIONAL\",[],[],[\"absent\"]],[\"mode\",\"CHOICE\",\"OPTIONAL\",[\"fast\",\"slow\"],[],[\"absent\"]],[\"width\",\"INTEGER\",\"OPTIONAL\",[],[],[\"present\",3]]]]]";

  @Test
  void writesAndReadsTheExactFrameIncludingAnEmptyPayload() {
    byte[] framed = SolvedData.write(CONTEXT, new byte[] {9, 8});
    assertArrayEquals(bytes("AEJOBDAT"), Arrays.copyOf(framed, FRAME_HEADER_BYTES));
    assertEquals(FRAME_VERSION, framed[FRAME_HEADER_BYTES]);
    assertEquals(
        CONTEXT.length, ByteBuffer.wrap(framed, FRAME_LENGTH_OFFSET, FRAME_LENGTH_BYTES).getInt());
    var read = SolvedData.read(framed).orElseThrow();
    assertArrayEquals(CONTEXT, CanonicalJson.write(read.constraints()));
    assertArrayEquals(new byte[] {9, 8}, read.payload());
    assertArrayEquals(
        new byte[0],
        SolvedData.read(SolvedData.write(CONTEXT, new byte[0])).orElseThrow().payload());
    var first = Engine.solvedPayload(framed, "solved");
    assertTrue(first.isReadOnly());
    assertEquals(PAYLOAD_FIRST_BYTE, first.get());
    assertEquals(PAYLOAD_FIRST_BYTE, Engine.solvedPayload(framed, "solved").get());
    var captured = Engine.solvedPayload(framed, "solved");
    framed[framed.length - 2] = 0;
    assertEquals(PAYLOAD_FIRST_BYTE, captured.get());
  }

  @Test
  void refusesFramingAndNoncanonicalOrMalformedContext() {
    byte[] valid = SolvedData.write(CONTEXT, new byte[0]);
    byte[] magic = valid.clone();
    magic[0] = 0;
    byte[] version = valid.clone();
    version[8] = 2;
    byte[] oversized = valid.clone();
    ByteBuffer.wrap(oversized, FRAME_LENGTH_OFFSET, FRAME_LENGTH_BYTES)
        .putInt(INVALID_NEGATIVE_CONTEXT_LENGTH);
    byte[] truncated = valid.clone();
    ByteBuffer.wrap(truncated, FRAME_LENGTH_OFFSET, FRAME_LENGTH_BYTES)
        .putInt(CONTEXT.length + TRUNCATION_LENGTH_INCREMENT);
    for (byte[] invalid :
        new byte[][] {
          new byte[0],
          magic,
          version,
          oversized,
          truncated,
          SolvedData.write(bytes("{}"), new byte[0]),
          SolvedData.write(
              bytes(
                  "{ \"bounds\":[[0,0,0],[1,1,1]],\"groups\":[],\"member\":\"solved\",\"protections\":[]}"),
              new byte[0]),
          SolvedData.write(
              bytes(
                  "{\"bounds\":[[2,0,0],[1,1,1]],\"groups\":[],\"member\":\"solved\",\"protections\":[]}"),
              new byte[0])
        }) {
      assertFalse(SolvedData.read(invalid).isPresent());
      assertEquals(
          "invalid solved data: solved",
          assertThrows(IllegalStateException.class, () -> Engine.solvedPayload(invalid, "solved"))
              .getMessage());
    }
  }

  @Test
  void blockDefaultsAcceptRegistryAvailabilityAndPerBlockEvidence() {
    for (String observation :
        List.of(
            "null",
            "true",
            "{\"minecraft:air\":{},\"minecraft:birch_log\":{\"axis\":\"x\"},\"test:missing\":null}")) {
      var envelope = SolvedData.read(withBlockDefaults(observation)).orElseThrow();
      assertArrayEquals(CONTEXT, CanonicalJson.write(envelope.constraints()));
    }
  }

  @Test
  void blockDefaultsRejectMalformedOrNoncanonicalEvidence() {
    for (String observation :
        List.of(
            "{}",
            "[]",
            "false",
            "{\"birch_log\":null}",
            "{\"minecraft:air\":false}",
            "{\"minecraft:birch_log\":{\"axis\":4}}",
            "{\"minecraft:birch_log\":{\"not a name\":\"x\"}}",
            "{\"minecraft:birch_log\":{\"axis\":\"not a value\"}}",
            "{\"minecraft:birch_log\":{\"axis\":\"x\",\"axis\":\"y\"}}",
            "{\"minecraft:birch_log\":{},\"minecraft:air\":{}}",
            "{\"minecraft:air\":{},\"minecraft:air\":null}")) {
      assertTrue(SolvedData.read(withBlockDefaults(observation)).isEmpty(), observation);
    }
  }

  private static byte[] withBlockDefaults(String observation) {
    String base = new String(CONTEXT, StandardCharsets.UTF_8);
    return SolvedData.write(
        bytes("{\"blockDefaults\":" + observation + "," + base.substring(1)), new byte[0]);
  }

  @Test
  void loweredBlocksHoldAFingerprintForEachBlockAndStandBetweenGroupsAndMember() {
    String digest = "\"" + Fingerprint.of(new byte[] {0}).text() + "\"";
    for (String observation :
        List.of("null", "true", "{\"minecraft:air\":" + digest + ",\"test:missing\":null}")) {
      var envelope = SolvedData.read(withLoweredBlocks(observation)).orElseThrow();
      assertArrayEquals(CONTEXT, CanonicalJson.write(envelope.constraints()));
    }
    for (String observation :
        List.of(
            "{}",
            "[]",
            "false",
            "{\"air\":" + digest + "}",
            "{\"minecraft:air\":true}",
            "{\"minecraft:air\":\"sha256:0\"}",
            "{\"minecraft:stone\":null,\"minecraft:air\":null}")) {
      assertTrue(SolvedData.read(withLoweredBlocks(observation)).isEmpty(), observation);
    }
  }

  private static byte[] withLoweredBlocks(String observation) {
    String base = new String(CONTEXT, StandardCharsets.UTF_8);
    return SolvedData.write(
        bytes(base.replace("\"member\"", "\"loweredBlocks\":" + observation + ",\"member\"")),
        new byte[0]);
  }

  @Test
  void readsCanonicalStrandedRequestsAndRejectsMalformedObservations() {
    String digest = "\"" + Fingerprint.of(new byte[] {0}).text() + "\"";
    String replacements = "[[[0,1,0],[\"minecraft:stone\",{}]]]";
    String row = "[[[]," + replacements + "]," + digest + "]";
    String clears = "[[2,0,0],[1,0,1],[0,1,0]]";
    assertTrue(SolvedData.read(withStrandedQueries("[" + row + "]")).isPresent());
    assertTrue(
        SolvedData.read(withStrandedQueries("[[[" + clears + ",[]]," + digest + "]]")).isPresent());
    assertTrue(SolvedData.read(withStrandedQueries("[[[[],[]]," + digest + "]]")).isPresent());
    for (String malformed :
        List.of(
            "[]",
            "[" + row + "," + row + "]",
            "[[[[[0,1,0],[1,0,0]],[]]," + digest + "]]",
            "[[[[[1,0,0],[2,0,-1]],[]]," + digest + "]]",
            "[[[[[0,1,0],[0,1,0]],[]]," + digest + "]]",
            "[[[[[0,1,0]]," + replacements + "]," + digest + "]]",
            "[[[[]," + replacements + "],\"invalid\"]]")) {
      assertTrue(SolvedData.read(withStrandedQueries(malformed)).isEmpty(), malformed);
    }
  }

  private static byte[] withStrandedQueries(String queries) {
    String base = new String(CONTEXT, StandardCharsets.UTF_8);
    return SolvedData.write(
        bytes(base.substring(0, base.length() - 1) + ",\"strandedQueries\":" + queries + "}"),
        new byte[0]);
  }

  @Test
  void checksKitReferenceRowsBeforeReplayingThem() {
    String rows = "[[\"a\",null],[\"b\",\"kits/a.aekit\"],[\"c\",\"fixture.kits:kits/b.aekit\"]]";
    assertTrue(SolvedData.read(withKitReferences(rows)).isPresent());
    for (String malformed :
        List.of(
            "[]",
            "{}",
            "[[\"a\"]]",
            "[[\"a\",false]]",
            "[[\"a\",null,null]]",
            "[[\"a\",null],[\"a\",null]]",
            "[[\"b\",null],[\"a\",null]]",
            "[[\"bad name\",null]]",
            "[[\"a\",\"../wall.aekit\"]]",
            "[[\"a\",\"kit.txt\"]]",
            "[[\"a\",\"fixture.kits:stores/kit.aekit\"]]",
            "[[\"a\",\"stores/kit.aekit\"]]",
            "[[\"a\",\"fixture.kits:bad:kit.aekit\"]]")) {
      assertTrue(SolvedData.read(withKitReferences(malformed)).isEmpty(), malformed);
    }
  }

  private static byte[] withKitReferences(String rows) {
    String base = new String(CONTEXT, StandardCharsets.UTF_8);
    return SolvedData.write(
        bytes(base.replace("\"member\"", "\"kitReferences\":" + rows + ",\"member\"")),
        new byte[0]);
  }

  @Test
  void acceptsTheSettledTypedAndGroupSelectionContexts() throws Exception {
    for (String fixture : new String[] {"typed-context", "group-selection", "canonical-context"}) {
      String text =
          Files.readString(
              Path.of(System.getProperty("assembly.fixtureRoot"), "jobs", fixture, "context.txt"));
      byte[] context = bytes(text.stripTrailing());
      assertArrayEquals(
          context,
          CanonicalJson.write(
              SolvedData.read(SolvedData.write(context, new byte[] {3}))
                  .orElseThrow()
                  .constraints()),
          fixture);
    }
  }

  @Test
  void acceptsAnIntegerListSettingAndRefusesOneThatHoldsAnythingButIntegers() {
    String held =
        "{\"bounds\":[[0,0,0],[1,1,1]],\"groups\":[[\"a\",\"g\",true,[[\"n\",\"INTEGERS\",\"OPTIONAL\",[],[],[\"present\",[3,-9223372036854775808,9223372036854775807,3]]]]]],\"member\":\"solved\",\"protections\":[]}";
    String empty =
        "{\"bounds\":[[0,0,0],[1,1,1]],\"groups\":[[\"a\",\"g\",true,[[\"n\",\"INTEGERS\",\"REQUIRED\",[],[],[\"present\",[]]]]]],\"member\":\"solved\",\"protections\":[]}";
    for (String context : new String[] {held, empty}) {
      assertArrayEquals(
          bytes(context),
          CanonicalJson.write(
              SolvedData.read(SolvedData.write(bytes(context), new byte[] {3}))
                  .orElseThrow()
                  .constraints()));
    }

    String strings =
        "{\"bounds\":[[0,0,0],[1,1,1]],\"groups\":[[\"a\",\"g\",true,[[\"n\",\"INTEGERS\",\"OPTIONAL\",[],[],[\"present\",[\"3\"]]]]]],\"member\":\"solved\",\"protections\":[]}";
    String scalar =
        "{\"bounds\":[[0,0,0],[1,1,1]],\"groups\":[[\"a\",\"g\",true,[[\"n\",\"INTEGERS\",\"OPTIONAL\",[],[],[\"present\",3]]]]],\"member\":\"solved\",\"protections\":[]}";
    for (String context : new String[] {strings, scalar}) {
      assertTrue(SolvedData.read(SolvedData.write(bytes(context), new byte[0])).isEmpty());
    }
  }

  @Test
  void rejectsBadTypedValuesAndDeclarationOrderBeforeAnyComparison() {
    String typed =
        "{\"bounds\":[[0,0,0],[1,1,1]],\"groups\":[[\"a\",\"g\",true,[[\"n\",\"NUMBER\",\"OPTIONAL\",[],[],[\"present\",[2,4]]]]]],\"member\":\"solved\",\"protections\":[]}";
    String duplicate =
        "{\"bounds\":[[0,0,0],[1,1,1]],\"groups\":[[\"a\",\"g\",true,[[\"n\",\"INTEGER\",\"OPTIONAL\",[],[],[\"absent\"]],[\"n\",\"INTEGER\",\"OPTIONAL\",[],[],[\"absent\"]]]]],\"member\":\"solved\",\"protections\":[]}";
    for (String context : new String[] {typed, duplicate}) {
      assertTrue(SolvedData.read(SolvedData.write(bytes(context), new byte[0])).isEmpty());
    }
  }

  @Test
  void defaultEvidenceCanCoexistWithAreaAndWorldEvidence() {
    String rows = "[[\"fixture.test\",\"grade\",\"-3/2\"],[\"fixture.test\",\"mode\",\"slow\"]]";
    String header = defaultContext(rows);
    String expanded =
        "{\"areaIntersections\":[[\"route\"],[[[],[]]]],\"areas\":[[\"route\"],[]],"
            + header.substring(1, header.length() - 1)
            + ",\"world\":[[\"entity\",[0,0,0],false]]}";
    byte[] payload = {PAYLOAD_FIRST_BYTE};

    assertArrayEquals(
        payload, SolvedData.read(SolvedData.write(bytes(header), payload)).orElseThrow().payload());
    var observed = SolvedData.read(SolvedData.write(bytes(expanded), payload)).orElseThrow();
    assertEquals(List.of("route"), observed.areas().orElseThrow().kinds());
    assertArrayEquals(payload, observed.payload());
  }

  @Test
  void rejectsNoncanonicalOrImpossibleIntersectionEvidence() {
    String cell = "[[0,0,0],[0,0,0]]";
    String above = "[[0,1,0],[0,1,0]]";
    String lowQuery = "[[" + cell + "],[]]";
    String highQuery = "[[" + above + "],[]]";
    String reversed = "[[1,0,0],[0,0,0]]";
    String outside = "[\"peer\",\"route\",\"work\"," + above + "]";
    String wrongKind = "[\"peer\",\"other\",\"work\"," + cell + "]";
    for (String evidence :
        List.of(
            "null",
            "[[\"route\"],[]]",
            "[[],[" + lowQuery + "]]",
            "[[\"route\",\"route\"],[" + lowQuery + "]]",
            "[[\"route\"],[" + lowQuery + "," + lowQuery + "]]",
            "[[\"route\"],[" + highQuery + "," + lowQuery + "]]",
            "[[\"route\"],[[[" + cell + "," + cell + "],[]]]]",
            "[[\"route\"],[[[" + above + "," + cell + "],[]]]]",
            "[[\"route\"],[[[" + reversed + "],[]]]]",
            "[[\"route\"],[[[" + cell + "],[" + outside + "]]]]",
            "[[\"route\"],[[[" + cell + "],[" + wrongKind + "]]]]")) {
      String context =
          "{\"areaIntersections\":"
              + evidence
              + ","
              + new String(CONTEXT, StandardCharsets.UTF_8).substring(1);
      assertTrue(
          SolvedData.read(SolvedData.write(bytes(context), new byte[0])).isEmpty(), evidence);
    }
  }

  @Test
  void defaultEvidenceMustBeCanonicalAndDescribeAnUnwrittenScalar() {
    for (String rows :
        List.of(
            "null",
            "[[\"fixture.test\",\"grade\",\"-6/4\"]]",
            "[[\"fixture.test\",\"grade\",\"1/1\"]]",
            "[[\"fixture.test\",\"grade\",1]]",
            "[[\"fixture.test\",\"mode\",\"unknown\"]]",
            "[[\"fixture.test\",\"width\",3]]",
            "[[\"fixture.other\",\"mode\",\"fast\"]]",
            "[[\"fixture.test\",\"grade\",null],[\"fixture.test\",\"grade\",\"1/2\"]]",
            "[[\"fixture.test\",\"mode\",\"fast\"],[\"fixture.test\",\"grade\",\"1/2\"]]")) {
      assertTrue(
          SolvedData.read(SolvedData.write(bytes(defaultContext(rows)), new byte[0])).isEmpty(),
          rows);
    }
  }

  private static String defaultContext(String rows) {
    return "{\"bounds\":[[0,0,0],[1,1,1]],\"groups\":"
        + DEFAULT_GROUPS
        + ",\"member\":\"solved\",\"protections\":[],\"settingDefaults\":"
        + rows
        + "}";
  }

  private static byte[] bytes(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }
}
