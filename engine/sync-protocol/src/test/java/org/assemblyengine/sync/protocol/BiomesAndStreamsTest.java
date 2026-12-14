package org.assemblyengine.sync.protocol;

import static org.assemblyengine.sync.protocol.Bodies.accepted;
import static org.assemblyengine.sync.protocol.Bodies.with;
import static org.assemblyengine.sync.protocol.Bodies.without;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.function.Function;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonValue;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/// Pins the wire models of biomes and of the snapshot stream: the biomes of a chunk and the rules
/// that tie them to the chunk's height, the biomes of a registry, the end frame of a stream and the
/// body of a stream request. A broken body is refused at the member that breaks the rule.
class BiomesAndStreamsTest {
  // A chunk of height 16 holds 16 by 16 by 16 cells and 4 by 4 by 4 biome cells, so 64 of them.
  private static final String SNAPSHOT =
      """
      {"box":{"count_x":3,"count_z":1,"cx":0,"cz":0},\
      "chunks":[{"biomes":{"palette":["minecraft:plains","minecraft:swamp"],"runs":[0,60,1,4]},\
      "chunk":[0,0],"palette":[{"block":"minecraft:stone","properties":{}}],"runs":[0,4096],\
      "status":"ok"},\
      {"chunk":[1,0],"status":"unsafe"},\
      {"biomes":{"palette":["minecraft:plains"],"runs":[0,64]},\
      "chunk":[2,0],"palette":[{"block":"minecraft:stone","properties":{}}],"runs":[0,4096],\
      "status":"ok"}],\
      "dimension":"minecraft:overworld","height":16,"min_y":0,"tick":5}\
      """;

  private static final String REGISTRY =
      """
      {"biomes":{"minecraft:plains":{"colormap":{"x":76,"y":76},"grass_modifier":"none",\
      "water_color":4159204},\
      "minecraft:swamp":{"colormap":{"x":50,"y":71},"foliage_color":6975545,\
      "grass_modifier":"swamp","water_color":6388580}},\
      "blocks":{"minecraft:stone":{"mod":"minecraft","states":{"default":{},"properties":{}},\
      "traits":{"block_entity":false}}},\
      "game":"1.20.1","mods":{"minecraft":"1.20.1"}}\
      """;

  private static final String COMPLETE = "{\"end\":{\"frames\":3,\"outcome\":\"complete\"}}";
  private static final String FAULT =
      """
      {"end":{"failure":{"code":"fault","message":"A chunk section holds a state the registry \
      does not list.","places":[{"member":"/boxes/2"}],"unlisted":0},"frames":2,\
      "outcome":"failed"}}\
      """;
  private static final String STOPPED =
      """
      {"end":{"failure":{"code":"stopped","message":"The server began to stop.","places":[],\
      "unlisted":0},"frames":1,"outcome":"failed"}}\
      """;

  private static final String REQUEST =
      """
      {"boxes":[{"count_x":1,"count_z":2,"cx":2,"cz":1},{"count_x":2,"count_z":1,"cx":0,"cz":0}],\
      "dimension":"minecraft:overworld"}\
      """;

  private static final Function<JsonValue, Parsed<?>> SNAPSHOT_READER = Snapshot::fromJson;
  private static final Function<JsonValue, Parsed<?>> REGISTRY_READER = Registry::fromJson;

  /// A body that should be refused, and the pointer of the member that should be named.
  private record Case(
      String name, Function<JsonValue, Parsed<?>> reader, JsonValue body, String place) {}

  /// An end frame that is not what the mod would write, and what reading it gives.
  private record Frame(String name, JsonValue body, long frames, StreamEnd.Code code, int places) {}

  @Test
  void aSnapshotWithBiomesIsWrittenBackAsTheSameBytes() {
    byte[] body = Bodies.bytes(SNAPSHOT);

    Snapshot read = accepted(Snapshot.read(body));

    assertArrayEquals(body, read.toBytes());
    var first = assertInstanceOf(SnapshotChunk.Ok.class, read.chunks().get(0));
    assertEquals(
        List.of("minecraft:plains", "minecraft:swamp"), first.biomes().orElseThrow().palette());
    assertEquals(
        List.of(new SnapshotChunk.Run(0, 60), new SnapshotChunk.Run(1, 4)),
        first.biomes().orElseThrow().runs());
  }

  @Test
  void aSnapshotWithNoBiomesIsStillRead() {
    String stored =
        SNAPSHOT
            .replace(
                "\"biomes\":{\"palette\":[\"minecraft:plains\",\"minecraft:swamp\"],\"runs\":[0,60,1,4]},",
                "")
            .replace("\"biomes\":{\"palette\":[\"minecraft:plains\"],\"runs\":[0,64]},", "");

    Snapshot read = accepted(Snapshot.read(Bodies.bytes(stored)));

    assertArrayEquals(Bodies.bytes(stored), read.toBytes());
    assertEquals(
        Optional.empty(), assertInstanceOf(SnapshotChunk.Ok.class, read.chunks().get(0)).biomes());
  }

  @TestFactory
  Stream<DynamicTest> brokenBiomesAreRefusedAtTheBrokenMember() {
    String chunk = "/chunks/0/biomes";
    return Stream.of(
            new Case(
                "a palette that repeats a biome",
                SNAPSHOT_READER,
                with(SNAPSHOT, chunk + "/palette", "[\"minecraft:plains\",\"minecraft:plains\"]"),
                chunk + "/palette/1"),
            new Case(
                "a biome id that is no resource location",
                SNAPSHOT_READER,
                with(SNAPSHOT, chunk + "/palette/0", "\"Plains\""),
                chunk + "/palette/0"),
            new Case(
                "an empty palette",
                SNAPSHOT_READER,
                with(SNAPSHOT, chunk + "/palette", "[]"),
                chunk + "/palette"),
            new Case(
                "runs that cover 63 of 64 biome cells",
                SNAPSHOT_READER,
                with(SNAPSHOT, chunk + "/runs", "[0,59,1,4]"),
                chunk + "/runs"),
            new Case(
                "runs that cover 65 of 64 biome cells",
                SNAPSHOT_READER,
                with(SNAPSHOT, chunk + "/runs", "[0,61,1,4]"),
                chunk + "/runs"),
            new Case(
                "runs that cover the 4096 cells, not the 64 biome cells",
                SNAPSHOT_READER,
                with(SNAPSHOT, chunk + "/runs", "[0,4000,1,96]"),
                chunk + "/runs"),
            new Case(
                "two runs with one index in a row",
                SNAPSHOT_READER,
                with(SNAPSHOT, chunk + "/runs", "[0,30,0,30,1,4]"),
                chunk + "/runs/2"),
            new Case(
                "a run of no cells",
                SNAPSHOT_READER,
                with(SNAPSHOT, chunk + "/runs", "[0,64,1,0]"),
                chunk + "/runs/3"),
            new Case(
                "a palette entry no run uses",
                SNAPSHOT_READER,
                with(SNAPSHOT, chunk + "/runs", "[0,64]"),
                chunk + "/palette"),
            new Case(
                "a run that uses the second biome first",
                SNAPSHOT_READER,
                with(SNAPSHOT, chunk + "/runs", "[1,4,0,60]"),
                chunk + "/runs/0"),
            new Case(
                "a run that names a biome past the palette",
                SNAPSHOT_READER,
                with(SNAPSHOT, chunk + "/runs", "[0,60,2,4]"),
                chunk + "/runs/2"),
            new Case(
                "runs that are not pairs",
                SNAPSHOT_READER,
                with(SNAPSHOT, chunk + "/runs", "[0,60,1]"),
                chunk + "/runs"),
            new Case(
                "a biomes object without runs",
                SNAPSHOT_READER,
                without(SNAPSHOT, chunk + "/runs"),
                chunk),
            new Case(
                "a member the biomes do not have",
                SNAPSHOT_READER,
                with(SNAPSHOT, chunk + "/extra", "1"),
                chunk + "/extra"),
            new Case(
                "biomes on a chunk that is not ok",
                SNAPSHOT_READER,
                with(
                    SNAPSHOT,
                    "/chunks/1/biomes",
                    "{\"palette\":[\"minecraft:plains\"],\"runs\":[0,64]}"),
                "/chunks/1/biomes"),
            new Case(
                "biomes on the first ok chunk and not on the last",
                SNAPSHOT_READER,
                without(SNAPSHOT, "/chunks/2/biomes"),
                "/chunks/2/biomes"),
            new Case(
                "biomes on the last ok chunk and not on the first",
                SNAPSHOT_READER,
                without(SNAPSHOT, "/chunks/0/biomes"),
                "/chunks/2/biomes"))
        .map(fixture ->
            dynamicTest(
                fixture.name(),
                () -> {
                  Parsed<?> parsed = fixture.reader().apply(fixture.body());

                  var invalid = assertInstanceOf(Parsed.Invalid.class, parsed);
                  assertEquals(RefusalCode.INVALID_MEMBERS, invalid.refusal().code());
                  assertEquals(
                      List.of(new Place.Member(fixture.place())), invalid.refusal().places());
                }));
  }

  @Test
  void aRegistryWithBiomesIsWrittenBackAsTheSameBytes() {
    byte[] body = Bodies.bytes(REGISTRY);

    Registry read = accepted(Registry.read(body));

    assertArrayEquals(body, read.toBytes());
    Registry.Biome swamp = read.biomes().get("minecraft:swamp");
    assertEquals(new Registry.Colormap(50, 71), swamp.colormap());
    assertEquals(OptionalInt.of(6975545), swamp.foliageColor());
    assertEquals(OptionalInt.empty(), swamp.grassColor());
    assertEquals(6388580, swamp.waterColor());
    assertEquals("swamp", swamp.grassModifier());
  }

  @Test
  void aRegistryWithNoBiomesIsStillReadAndWrittenWithNone() {
    String stored =
        REGISTRY.substring(0, REGISTRY.indexOf("\"biomes\""))
            + REGISTRY.substring(REGISTRY.indexOf("\"blocks\""));

    Registry read = accepted(Registry.read(Bodies.bytes(stored)));

    assertEquals(0, read.biomes().size());
    assertArrayEquals(Bodies.bytes(stored), read.toBytes());
  }

  @Test
  void theBiomesOfARegistryAreWrittenInCodePointOrderWhateverOrderTheyWereBuiltIn() {
    Registry read = accepted(Registry.read(Bodies.bytes(REGISTRY)));
    var reversed = new LinkedHashMap<String, Registry.Biome>();
    List.of("minecraft:swamp", "minecraft:plains")
        .forEach(id -> reversed.put(id, read.biomes().get(id)));

    var rebuilt = new Registry(read.game(), read.mods(), read.blocks(), reversed);

    assertArrayEquals(read.toBytes(), rebuilt.toBytes());
  }

  @TestFactory
  Stream<DynamicTest> brokenBiomesOfARegistryAreRefusedAtTheBrokenMember() {
    String swamp = "/biomes/minecraft:swamp";
    return Stream.of(
            new Case(
                "no biome at all", REGISTRY_READER, with(REGISTRY, "/biomes", "{}"), "/biomes"),
            new Case(
                "a biome id that is no resource location",
                REGISTRY_READER,
                with(
                    REGISTRY,
                    "/biomes/Swamp",
                    "{\"colormap\":{\"x\":1,\"y\":1},\"grass_modifier\":\"none\",\"water_color\":1}"),
                "/biomes/Swamp"),
            new Case(
                "a water color past 24 bits",
                REGISTRY_READER,
                with(REGISTRY, swamp + "/water_color", "16777216"),
                swamp + "/water_color"),
            new Case(
                "a water color below zero",
                REGISTRY_READER,
                with(REGISTRY, swamp + "/water_color", "-1"),
                swamp + "/water_color"),
            new Case(
                "a foliage color past 24 bits",
                REGISTRY_READER,
                with(REGISTRY, swamp + "/foliage_color", "16777216"),
                swamp + "/foliage_color"),
            new Case(
                "a grass color below zero",
                REGISTRY_READER,
                with(REGISTRY, swamp + "/grass_color", "-1"),
                swamp + "/grass_color"),
            new Case(
                "a colormap x past 255",
                REGISTRY_READER,
                with(REGISTRY, swamp + "/colormap/x", "256"),
                swamp + "/colormap/x"),
            new Case(
                "a colormap y below zero",
                REGISTRY_READER,
                with(REGISTRY, swamp + "/colormap/y", "-1"),
                swamp + "/colormap/y"),
            new Case(
                "a grass modifier that is no name",
                REGISTRY_READER,
                with(REGISTRY, swamp + "/grass_modifier", "\"Swamp\""),
                swamp + "/grass_modifier"),
            new Case(
                "a biome with no colormap",
                REGISTRY_READER,
                without(REGISTRY, swamp + "/colormap"),
                swamp),
            new Case(
                "a biome with no water color",
                REGISTRY_READER,
                without(REGISTRY, swamp + "/water_color"),
                swamp),
            new Case(
                "a member the biome does not have",
                REGISTRY_READER,
                with(REGISTRY, swamp + "/sky_color", "1"),
                swamp + "/sky_color"))
        .map(fixture ->
            dynamicTest(
                fixture.name(),
                () -> {
                  Parsed<?> parsed = fixture.reader().apply(fixture.body());

                  var invalid = assertInstanceOf(Parsed.Invalid.class, parsed);
                  assertEquals(RefusalCode.INVALID_MEMBERS, invalid.refusal().code());
                  assertEquals(
                      List.of(new Place.Member(fixture.place())), invalid.refusal().places());
                }));
  }

  @TestFactory
  Stream<DynamicTest> anEndFrameIsWrittenBackAsTheSameBytes() {
    return Stream.of(COMPLETE, FAULT, STOPPED)
        .map(frame ->
            dynamicTest(
                frame.substring(0, Math.min(40, frame.length())),
                () -> {
                  byte[] body = Bodies.bytes(frame);

                  StreamEnd end = accepted(StreamEnd.read(body));

                  assertArrayEquals(body, end.toBytes());
                }));
  }

  @Test
  void anEndFrameKnowsHowTheStreamWent() {
    StreamEnd complete = accepted(StreamEnd.read(Bodies.bytes(COMPLETE)));
    StreamEnd fault = accepted(StreamEnd.read(Bodies.bytes(FAULT)));
    StreamEnd stopped = accepted(StreamEnd.read(Bodies.bytes(STOPPED)));

    assertEquals(new StreamEnd.Complete(3), complete);
    assertEquals(2, fault.frames());
    assertEquals(
        StreamEnd.Code.FAULT, assertInstanceOf(StreamEnd.Failed.class, fault).failure().code());
    assertEquals(
        StreamEnd.Code.STOPPED, assertInstanceOf(StreamEnd.Failed.class, stopped).failure().code());
  }

  // The schema holds an end frame to its shape and leaves the rules of what the mod writes to the
  // one who writes it, so each of these frames is read and the one who reads a stream judges it.
  @TestFactory
  Stream<DynamicTest> anEndFrameTheSchemaAcceptsIsReadWhateverTheModWouldWrite() {
    var sixtyThreeChunks = new StringBuilder();
    for (int i = 0; i < 63; i++) {
      sixtyThreeChunks.append(i == 0 ? "" : ",").append("{\"chunk\":[").append(i).append(",0]}");
    }
    return Stream.of(
            new Frame(
                "a fault that names another box than the one being read",
                with(FAULT, "/end/failure/places/0/member", "\"/boxes/1\""),
                2,
                StreamEnd.Code.FAULT,
                1),
            new Frame(
                "a fault that names no place",
                with(FAULT, "/end/failure/places", "[]"),
                2,
                StreamEnd.Code.FAULT,
                0),
            new Frame(
                "a stop that names a place",
                with(STOPPED, "/end/failure/places", "[{\"member\":\"/boxes/1\"}]"),
                1,
                StreamEnd.Code.STOPPED,
                1),
            new Frame(
                "unlisted places beside fewer than 64 listed",
                with(
                    with(FAULT, "/end/failure/places", "[" + sixtyThreeChunks + "]"),
                    "/end/failure/unlisted",
                    "5"),
                2,
                StreamEnd.Code.FAULT,
                63))
        .map(frame ->
            dynamicTest(
                frame.name(),
                () -> {
                  byte[] body = canonical(frame.body());

                  StreamEnd end = accepted(StreamEnd.read(body));

                  var failed = assertInstanceOf(StreamEnd.Failed.class, end);
                  assertEquals(frame.frames(), failed.frames());
                  assertEquals(frame.code(), failed.failure().code());
                  assertEquals(frame.places(), failed.failure().places().size());
                  assertArrayEquals(body, end.toBytes());
                }));
  }

  @Test
  void aFaultWhoseCountIsWrongIsReadSoThatItsReaderCanJudgeTheCount() {
    // The end frame of the end-failed-count-wrong case: three frames written when two arrived, and
    // a fault at the box after the second.
    StreamEnd end = accepted(StreamEnd.read(canonical(with(FAULT, "/end/frames", "3"))));

    var failed = assertInstanceOf(StreamEnd.Failed.class, end);
    assertEquals(3, failed.frames());
    assertEquals(List.of(new Place.Member("/boxes/2")), failed.failure().places());
  }

  @Test
  void theModWritesAFaultAtTheBoxItWasReadingAndAStopAtNoPlace() {
    StreamEnd fault =
        StreamEnd.fault(2, "A chunk section holds a state the registry does not list.");
    StreamEnd stopped = StreamEnd.stopped(1, "The server began to stop.");

    assertArrayEquals(Bodies.bytes(FAULT), fault.toBytes());
    assertArrayEquals(Bodies.bytes(STOPPED), stopped.toBytes());
  }

  @TestFactory
  Stream<DynamicTest> aBrokenEndFrameIsRefusedAtTheBrokenMember() {
    Function<JsonValue, Parsed<?>> end = body -> StreamEnd.read(canonical(body));
    return Stream.of(
            new Case(
                "a failed outcome with no failure", end, without(FAULT, "/end/failure"), "/end"),
            new Case(
                "a complete outcome with a failure",
                end,
                with(FAULT, "/end/outcome", "\"complete\""),
                "/end"),
            new Case(
                "an outcome that is neither",
                end,
                with(COMPLETE, "/end/outcome", "\"done\""),
                "/end/outcome"),
            new Case("a negative count", end, with(COMPLETE, "/end/frames", "-1"), "/end/frames"),
            new Case(
                "a failure code the stream does not have",
                end,
                with(FAULT, "/end/failure/code", "\"expectation_failed\""),
                "/end/failure/code"),
            new Case(
                "a failure with an empty message",
                end,
                with(FAULT, "/end/failure/message", "\"\""),
                "/end/failure/message"),
            new Case("a member beside end", end, with(COMPLETE, "/extra", "1"), "/extra"),
            new Case("a member in end", end, with(COMPLETE, "/end/extra", "1"), "/end/extra"))
        .map(fixture ->
            dynamicTest(
                fixture.name(),
                () -> {
                  Parsed<?> parsed = fixture.reader().apply(fixture.body());

                  var invalid = assertInstanceOf(Parsed.Invalid.class, parsed);
                  assertEquals(RefusalCode.INVALID_MEMBERS, invalid.refusal().code());
                  assertEquals(
                      List.of(new Place.Member(fixture.place())), invalid.refusal().places());
                }));
  }

  @Test
  void aStreamRequestIsWrittenBackAsTheSameBytes() {
    byte[] body = Bodies.bytes(REQUEST);

    SnapshotStreamRequest read = accepted(SnapshotStreamRequest.read(body));

    assertArrayEquals(body, read.toBytes());
    assertEquals("minecraft:overworld", read.dimension());
    assertEquals(
        List.of(new Snapshot.Area(2, 1, 1, 2), new Snapshot.Area(0, 0, 2, 1)), read.boxes());
  }

  @TestFactory
  Stream<DynamicTest> aBrokenStreamRequestIsRefusedAtTheBrokenMember() {
    Function<JsonValue, Parsed<?>> request = body -> SnapshotStreamRequest.read(canonical(body));
    return Stream.of(
            new Case("no box", request, with(REQUEST, "/boxes", "[]"), "/boxes"),
            new Case(
                "a count of zero in the second box",
                request,
                with(REQUEST, "/boxes/1/count_x", "0"),
                "/boxes/1/count_x"),
            new Case(
                "a count past 2112",
                request,
                with(REQUEST, "/boxes/0/count_z", "2113"),
                "/boxes/0/count_z"),
            new Case(
                "a chunk coordinate past the largest",
                request,
                with(REQUEST, "/boxes/1/cx", "1875001"),
                "/boxes/1/cx"),
            new Case(
                "a box without a count", request, without(REQUEST, "/boxes/1/count_z"), "/boxes/1"),
            new Case(
                "a dimension that is no resource location",
                request,
                with(REQUEST, "/dimension", "\"Overworld\""),
                "/dimension"),
            new Case("no dimension", request, without(REQUEST, "/dimension"), ""),
            new Case(
                "a member the request does not have", request, with(REQUEST, "/key", "1"), "/key"))
        .map(fixture ->
            dynamicTest(
                fixture.name(),
                () -> {
                  Parsed<?> parsed = fixture.reader().apply(fixture.body());

                  var invalid = assertInstanceOf(Parsed.Invalid.class, parsed);
                  assertEquals(RefusalCode.INVALID_MEMBERS, invalid.refusal().code());
                  assertEquals(
                      List.of(new Place.Member(fixture.place())), invalid.refusal().places());
                }));
  }

  @Test
  void boxesThatOverlapAndRepeatAreAllKept() {
    String body =
        "{\"boxes\":[{\"count_x\":2,\"count_z\":2,\"cx\":0,\"cz\":0},"
            + "{\"count_x\":2,\"count_z\":2,\"cx\":0,\"cz\":0},"
            + "{\"count_x\":2,\"count_z\":2,\"cx\":1,\"cz\":1}],\"dimension\":\"minecraft:overworld\"}";

    SnapshotStreamRequest read = accepted(SnapshotStreamRequest.read(Bodies.bytes(body)));

    assertEquals(3, read.boxes().size());
  }

  /// The canonical bytes of a JSON value a test edited.
  private static byte[] canonical(JsonValue body) {
    return CanonicalJson.write(body);
  }
}
