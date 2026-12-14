package org.assemblyengine.sync.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Parsed;
import org.assemblyengine.sync.protocol.Place;
import org.assemblyengine.sync.protocol.Refusal;
import org.assemblyengine.sync.protocol.RefusalCode;
import org.assemblyengine.sync.protocol.Route;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.sync.protocol.SnapshotStreamRequest;
import org.assemblyengine.sync.protocol.StreamEnd;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/// Pins the snapshot stream route with a fake game: the request is checked whole before any box is
/// read and in a fixed order, one frame answers each box in the order of the list, a box is read
/// only when its line is asked for, the ticks do not decrease, and a failure or a stop after the
/// answer began ends the stream with a frame that says so.
class StreamRoutesTest {
  private static final String OVERWORLD = "minecraft:overworld";
  private static final int MAX_BODY = 67_108_864;

  private static byte[] request(String dimension, Snapshot.Area... boxes) {
    return request(dimension, List.of(boxes));
  }

  private static byte[] request(String dimension, List<Snapshot.Area> boxes) {
    return new SnapshotStreamRequest(dimension, boxes).toBytes();
  }

  private static byte[] text(String body) {
    return body.getBytes(StandardCharsets.UTF_8);
  }

  private static FakeGame world() {
    return new FakeGame().full(OVERWORLD, -3, -3, 9, 9);
  }

  /// Every line the source makes, in order.
  private static List<String> drain(Reply reply) {
    var lines = new ArrayList<String>();
    FrameSource source = reply.stream().orElseThrow();
    for (Optional<FrameSource.Line> line = source.next(); line.isPresent(); line = source.next()) {
      lines.add(line.get().text());
    }
    return lines;
  }

  private static Snapshot frame(String line) {
    assertTrue(line.endsWith("\n"), "a line ends in a line feed");
    Parsed<Snapshot> parsed = Snapshot.read(text(line.substring(0, line.length() - 1)));
    if (parsed instanceof Parsed.Accepted<Snapshot> accepted) {
      return accepted.value();
    }
    throw new AssertionError("not a snapshot: " + line);
  }

  private static StreamEnd end(String line) {
    assertTrue(line.endsWith("\n"), "a line ends in a line feed");
    Parsed<StreamEnd> parsed = StreamEnd.read(text(line.substring(0, line.length() - 1)));
    if (parsed instanceof Parsed.Accepted<StreamEnd> accepted) {
      return accepted.value();
    }
    throw new AssertionError("not an end frame: " + line);
  }

  @Test
  void eachBoxIsAnsweredByASnapshotInTheOrderOfTheListNotOfThePosition() {
    var game = world();
    var routes = Fixtures.routes(game);
    var boxes =
        List.of(
            new Snapshot.Area(2, 1, 1, 2),
            new Snapshot.Area(0, 0, 2, 1),
            new Snapshot.Area(3, 0, 1, 1));

    Reply reply = routes.handle(Fixtures.post("/v1/snapshot/stream", request(OVERWORLD, boxes)));
    List<String> lines = drain(reply);

    assertEquals(200, reply.status());
    assertEquals(4, lines.size());
    for (int i = 0; i < boxes.size(); i++) {
      Snapshot frame = frame(lines.get(i));
      assertEquals(OVERWORLD, frame.dimension());
      assertEquals(boxes.get(i), frame.box());
    }
    assertEquals(new StreamEnd.Complete(3), end(lines.get(3)));
  }

  @Test
  void boxesThatOverlapRepeatOrTouchAreAnsweredOneByOneAsIfEachWereAlone() {
    var game = world();
    var routes = Fixtures.routes(game);
    var first = new Snapshot.Area(0, 0, 2, 2);
    var boxes = List.of(first, new Snapshot.Area(1, 1, 2, 2), first, new Snapshot.Area(2, 0, 1, 1));

    List<String> lines =
        drain(routes.handle(Fixtures.post("/v1/snapshot/stream", request(OVERWORLD, boxes))));

    assertEquals(5, lines.size());
    var alone = new ArrayList<Snapshot>();
    for (int i = 0; i < boxes.size(); i++) {
      Snapshot frame = frame(lines.get(i));
      assertEquals(boxes.get(i), frame.box());
      alone.add(frame);
    }
    assertEquals(alone.get(0).chunks(), alone.get(2).chunks());
    assertEquals(new StreamEnd.Complete(4), end(lines.get(4)));
  }

  @Test
  void aFrameIsASnapshotOfItsBoxReadInItsOwnTickAndTicksNeverDecrease() {
    var game = world();
    var routes = Fixtures.routes(game);
    var boxes = List.of(new Snapshot.Area(0, 0, 1, 1), new Snapshot.Area(5, 0, 1, 1));

    List<String> lines =
        drain(routes.handle(Fixtures.post("/v1/snapshot/stream", request(OVERWORLD, boxes))));

    long first = frame(lines.get(0)).tick();
    long second = frame(lines.get(1)).tick();
    assertEquals(game.tickOfFirst("recordOf 0,0"), first);
    assertEquals(game.tickOfFirst("recordOf 5,0"), second);
    assertTrue(second > first);
  }

  @Test
  void aBoxIsReadOnlyWhenItsLineIsAskedFor() {
    var game = world();
    var routes = Fixtures.routes(game);
    var boxes = List.of(new Snapshot.Area(0, 0, 1, 1), new Snapshot.Area(5, 0, 1, 1));
    Reply reply = routes.handle(Fixtures.post("/v1/snapshot/stream", request(OVERWORLD, boxes)));
    FrameSource source = reply.stream().orElseThrow();

    // The dimension is looked up when the request is checked, and no box is read yet.
    assertEquals(List.of("task"), game.questions());

    source.next();
    assertTrue(game.questions().contains("recordOf 0,0"));
    assertFalse(game.questions().contains("recordOf 5,0"), "the second box waits for its turn");

    source.next();
    assertTrue(game.questions().contains("recordOf 5,0"));
  }

  @Test
  void aStreamReadsAndChangesNothing() {
    var game = world();
    var routes = Fixtures.routes(game);
    var boxes = List.of(new Snapshot.Area(0, 0, 2, 2), new Snapshot.Area(0, 0, 2, 2));

    drain(routes.handle(Fixtures.post("/v1/snapshot/stream", request(OVERWORLD, boxes))));

    assertEquals(List.of(), game.writes());
    assertEquals(List.of(), game.retains());
  }

  @Test
  void aTotalOverTheLimitOfASnapshotIsAnsweredBecauseTheLimitIsOnAFrame() {
    var game = new FakeGame();
    var routes = Fixtures.routes(game);
    var boxes = List.of(new Snapshot.Area(0, 0, 48, 44), new Snapshot.Area(48, 0, 48, 44));

    Reply reply = routes.handle(Fixtures.post("/v1/snapshot/stream", request(OVERWORLD, boxes)));
    List<String> lines = drain(reply);

    assertEquals(200, reply.status());
    assertEquals(2112, frame(lines.get(0)).chunks().size());
    assertEquals(2112, frame(lines.get(1)).chunks().size());
    assertEquals(new StreamEnd.Complete(2), end(lines.get(2)));
  }

  @Test
  void theFrameOfABoxHoldsTheBiomesOfItsOkChunks() {
    var cells = new ArrayList<String>();
    for (int cell = 0; cell < FakeGame.BIOME_CELLS_PER_CHUNK; cell++) {
      cells.add(cell < 10 ? "minecraft:swamp" : FakeGame.PLAINS);
    }
    var game = world().biomes(1, 0, cells);
    var routes = Fixtures.routes(game);

    List<String> lines =
        drain(
            routes.handle(
                Fixtures.post(
                    "/v1/snapshot/stream", request(OVERWORLD, new Snapshot.Area(0, 0, 2, 1)))));

    var chunks = frame(lines.get(0)).chunks();
    var plain = assertInstanceOf(SnapshotChunk.Ok.class, chunks.get(0));
    var swampy = assertInstanceOf(SnapshotChunk.Ok.class, chunks.get(1));
    assertEquals(List.of(FakeGame.PLAINS), plain.biomes().orElseThrow().palette());
    assertEquals(
        List.of("minecraft:swamp", FakeGame.PLAINS), swampy.biomes().orElseThrow().palette());
  }

  /// A request, what it should be answered with, and what it may have read.
  private record Refused(
      String name,
      Request request,
      RefusalCode code,
      List<Place> places,
      long unlisted,
      List<String> questions) {}

  private static Request postWithoutKey(byte[] body) {
    return new Request("POST", "/v1/snapshot/stream", "", "", ByteBuffer.wrap(body));
  }

  private static Request post(byte[] body) {
    return Fixtures.post("/v1/snapshot/stream", body);
  }

  private static List<Place> members(String... pointers) {
    var places = new ArrayList<Place>();
    for (String pointer : pointers) {
      places.add(new Place.Member(pointer));
    }
    return places;
  }

  private static byte[] over(int boxes) {
    var list = new ArrayList<Snapshot.Area>();
    for (int i = 0; i < boxes; i++) {
      list.add(new Snapshot.Area(i, 0, 47, 45));
    }
    return new SnapshotStreamRequest(OVERWORLD, list).toBytes();
  }

  @TestFactory
  Stream<DynamicTest> aRequestThatCannotBeAnsweredIsRefusedWholeAndNothingIsRead() {
    byte[] garbage = new byte[MAX_BODY + 1];
    var big = new Snapshot.Area(0, 0, 47, 45);
    var edge = new Snapshot.Area(1_875_000, 0, 2, 1);
    var small = new Snapshot.Area(0, 0, 1, 1);
    return Stream.of(
            new Refused(
                "a request without the key is answered 401 whatever its body",
                postWithoutKey(text("{ not json")),
                RefusalCode.UNAUTHORIZED,
                List.of(),
                0,
                List.of()),
            new Refused(
                "a body over the limit without the key is answered 401 and not 413",
                postWithoutKey(garbage),
                RefusalCode.UNAUTHORIZED,
                List.of(),
                0,
                List.of()),
            new Refused(
                "a body over the limit is answered 413 before it is read as JSON",
                post(garbage),
                RefusalCode.BODY_TOO_LARGE,
                List.of(),
                0,
                List.of()),
            new Refused(
                "a body of exactly the limit is not over it",
                post(new byte[MAX_BODY]),
                RefusalCode.INVALID_JSON,
                List.of(),
                0,
                List.of()),
            new Refused(
                "a body that is not JSON beats a parameter the route does not take",
                new Request(
                    "POST",
                    "/v1/snapshot/stream",
                    "x=1",
                    "Bearer " + Fixtures.KEY,
                    ByteBuffer.wrap(text("{ not json"))),
                RefusalCode.INVALID_JSON,
                List.of(),
                0,
                List.of()),
            new Refused(
                "a body that is not canonical JSON",
                post(
                    text(
                        "{\"boxes\": [{\"count_x\":1,\"count_z\":1,\"cx\":0,\"cz\":0}],"
                            + "\"dimension\":\"minecraft:overworld\"}")),
                RefusalCode.INVALID_JSON,
                List.of(),
                0,
                List.of()),
            new Refused(
                "a count of zero in the second box",
                post(
                    text(
                        "{\"boxes\":[{\"count_x\":1,\"count_z\":1,\"cx\":0,\"cz\":0},"
                            + "{\"count_x\":0,\"count_z\":1,\"cx\":1,\"cz\":0}],"
                            + "\"dimension\":\"minecraft:overworld\"}")),
                RefusalCode.INVALID_MEMBERS,
                members("/boxes/1/count_x"),
                0,
                List.of()),
            new Refused(
                "no box",
                post(text("{\"boxes\":[],\"dimension\":\"minecraft:overworld\"}")),
                RefusalCode.INVALID_MEMBERS,
                members("/boxes"),
                0,
                List.of()),
            new Refused(
                "a member beats a box over the limit that comes after it",
                post(
                    text(
                        "{\"boxes\":[{\"count_x\":0,\"count_z\":1,\"cx\":0,\"cz\":0},"
                            + "{\"count_x\":47,\"count_z\":45,\"cx\":5,\"cz\":0}],"
                            + "\"dimension\":\"minecraft:overworld\"}")),
                RefusalCode.INVALID_MEMBERS,
                members("/boxes/0/count_x"),
                0,
                List.of()),
            new Refused(
                "a parameter the route does not take",
                new Request(
                    "POST",
                    "/v1/snapshot/stream",
                    "x=1",
                    "Bearer " + Fixtures.KEY,
                    ByteBuffer.wrap(request(OVERWORLD, small))),
                RefusalCode.INVALID_MEMBERS,
                List.of(new Place.Parameter("x")),
                0,
                List.of()),
            new Refused(
                "boxes over the limit are named, and only they, in the order of the list",
                post(request(OVERWORLD, big, small, new Snapshot.Area(50, 0, 48, 45))),
                RefusalCode.TOO_MANY_CHUNKS,
                members("/boxes/0", "/boxes/2"),
                0,
                List.of()),
            new Refused(
                "a box of exactly the limit is not over it",
                post(request("example:moon", new Snapshot.Area(0, 0, 48, 44))),
                RefusalCode.UNKNOWN_DIMENSION,
                members("/dimension"),
                0,
                List.of("task")),
            new Refused(
                "a box over the limit is answered by the count in a dimension the server lacks",
                post(request("example:moon", new Snapshot.Area(0, 0, 48, 45))),
                RefusalCode.TOO_MANY_CHUNKS,
                members("/boxes/0"),
                0,
                List.of()),
            new Refused(
                "the first 64 boxes over the limit are listed and the rest counted",
                post(over(65)),
                RefusalCode.TOO_MANY_CHUNKS,
                firstBoxes(64),
                1,
                List.of()),
            new Refused(
                "a box that reaches past the largest chunk coordinate cannot be named",
                post(request(OVERWORLD, small, edge)),
                RefusalCode.INVALID_MEMBERS,
                members("/boxes/1/count_x"),
                0,
                List.of()),
            new Refused(
                "a box that reaches past the largest chunk coordinate in z cannot be named",
                post(request(OVERWORLD, small, new Snapshot.Area(0, 1_875_000, 1, 2))),
                RefusalCode.INVALID_MEMBERS,
                members("/boxes/1/count_z"),
                0,
                List.of()),
            new Refused(
                "a box over the limit beats one past the edge",
                post(request(OVERWORLD, edge, big)),
                RefusalCode.TOO_MANY_CHUNKS,
                members("/boxes/1"),
                0,
                List.of()),
            new Refused(
                "a dimension the server does not have",
                post(request("example:moon", small)),
                RefusalCode.UNKNOWN_DIMENSION,
                members("/dimension"),
                0,
                List.of("task")))
        .map(refused ->
            dynamicTest(
                refused.name(),
                () -> {
                  var game = world();
                  var routes = Fixtures.routes(game);

                  Reply reply = routes.handle(refused.request());

                  Refusal refusal = Fixtures.refusal(reply, Route.SNAPSHOT_STREAM);
                  assertEquals(refused.code().status(), reply.status());
                  assertEquals(refused.code(), refusal.code());
                  assertEquals(refused.places(), refusal.places());
                  assertEquals(refused.unlisted(), refusal.unlisted());
                  assertTrue(reply.stream().isEmpty(), "a refusal is never a stream");
                  assertEquals(refused.questions(), game.questions());
                }));
  }

  private static List<Place> firstBoxes(int count) {
    var places = new ArrayList<Place>();
    for (int i = 0; i < count; i++) {
      places.add(new Place.Member("/boxes/" + i));
    }
    return places;
  }

  @TestFactory
  Stream<DynamicTest> aBoxThatEndsOnTheLargestChunkCoordinateIsAnswered() {
    return Stream.of(new Snapshot.Area(1_874_999, 0, 2, 1), new Snapshot.Area(0, 1_874_999, 1, 2))
        .map(box ->
            dynamicTest(
                box.toString(),
                () -> {
                  var routes = Fixtures.routes(new FakeGame());

                  Reply reply =
                      routes.handle(Fixtures.post("/v1/snapshot/stream", request(OVERWORLD, box)));
                  List<String> lines = drain(reply);

                  assertEquals(200, reply.status());
                  assertEquals(box, frame(lines.get(0)).box());
                  assertEquals(new StreamEnd.Complete(1), end(lines.get(1)));
                }));
  }

  @Test
  void aRequestThatIsValidIsAnswered200WhateverComesAfter() {
    var game = world().failCalls("readChunk", () -> new IllegalStateException("x"), 1);
    var routes = Fixtures.routes(game);

    Reply reply =
        routes.handle(
            Fixtures.post(
                "/v1/snapshot/stream", request(OVERWORLD, new Snapshot.Area(0, 0, 1, 1))));

    assertEquals(200, reply.status());
    assertTrue(reply.stream().isPresent());
  }

  @Test
  void aBoxThatBreaksAnInvariantEndsTheStreamWithAFaultNamingTheBoxAndKeepsTheFramesBefore() {
    var game =
        world().failCalls("readChunk", () -> new IllegalStateException("a state is unknown"), 2);
    var routes = Fixtures.routes(game);
    var boxes =
        List.of(
            new Snapshot.Area(0, 0, 1, 1),
            new Snapshot.Area(5, 0, 1, 1),
            new Snapshot.Area(7, 0, 1, 1));

    List<String> lines =
        drain(routes.handle(Fixtures.post("/v1/snapshot/stream", request(OVERWORLD, boxes))));

    assertEquals(2, lines.size());
    assertEquals(boxes.get(0), frame(lines.get(0)).box());
    var failed = assertInstanceOf(StreamEnd.Failed.class, end(lines.get(1)));
    assertEquals(1, failed.frames());
    assertEquals(StreamEnd.Code.FAULT, failed.failure().code());
    assertEquals(List.of(new Place.Member("/boxes/1")), failed.failure().places());
    assertTrue(failed.failure().message().contains("a state is unknown"));
    assertFalse(game.questions().contains("recordOf 7,0"), "no box is read after the fault");
  }

  // A task that runs inline, on the server thread or after the server has stopped, and a game that
  // rethrows what storage threw, raise these as they are and not wrapped.
  @TestFactory
  Stream<DynamicTest> aFailureOfStorageOrOfAnArgumentIsAFaultLikeAnyOther() {
    return Stream.<Supplier<RuntimeException>>of(
            () -> new UncheckedIOException(new IOException("the region file is gone")),
            () -> new IllegalArgumentException("a position is out of range"))
        .map(failure ->
            dynamicTest(
                failure.get().getClass().getSimpleName(),
                () -> {
                  var game = world().failCalls("readChunk", failure, 1);
                  var routes = Fixtures.routes(game);

                  List<String> lines =
                      drain(
                          routes.handle(
                              Fixtures.post(
                                  "/v1/snapshot/stream",
                                  request(OVERWORLD, new Snapshot.Area(0, 0, 1, 1)))));

                  assertEquals(1, lines.size());
                  var failed = assertInstanceOf(StreamEnd.Failed.class, end(lines.get(0)));
                  assertEquals(StreamEnd.Code.FAULT, failed.failure().code());
                  assertEquals(List.of(new Place.Member("/boxes/0")), failed.failure().places());
                }));
  }

  @Test
  void aServerThatBeginsToStopAfterTheLastFrameStillEndsTheStreamComplete() {
    var game = world();
    var stopping = new AtomicBoolean();
    var routes = Fixtures.routes(game, stopping::get, StreamTrace.NONE);
    Reply reply =
        routes.handle(
            Fixtures.post(
                "/v1/snapshot/stream", request(OVERWORLD, new Snapshot.Area(0, 0, 1, 1))));
    FrameSource source = reply.stream().orElseThrow();

    source.next();
    stopping.set(true);
    FrameSource.Line last = source.next().orElseThrow();

    assertEquals(new StreamEnd.Complete(1), end(last.text()));
  }

  @Test
  void aFaultInTheFirstBoxIsAnEndFrameAlone() {
    var game = world().failCalls("readChunk", () -> new IllegalStateException("x"), 1);
    var routes = Fixtures.routes(game);

    List<String> lines =
        drain(
            routes.handle(
                Fixtures.post(
                    "/v1/snapshot/stream", request(OVERWORLD, new Snapshot.Area(0, 0, 1, 1)))));

    assertEquals(1, lines.size());
    var failed = assertInstanceOf(StreamEnd.Failed.class, end(lines.get(0)));
    assertEquals(0, failed.frames());
    assertEquals(List.of(new Place.Member("/boxes/0")), failed.failure().places());
  }

  @Test
  void afterTheEndFrameThereIsNothingMore() {
    var game = world().failCalls("readChunk", () -> new IllegalStateException("x"), 1);
    var routes = Fixtures.routes(game);
    Reply reply =
        routes.handle(
            Fixtures.post(
                "/v1/snapshot/stream", request(OVERWORLD, new Snapshot.Area(0, 0, 1, 1))));
    FrameSource source = reply.stream().orElseThrow();

    source.next();

    assertEquals(Optional.empty(), source.next());
    assertEquals(Optional.empty(), source.next());
  }

  @Test
  void aServerThatBeginsToStopBetweenBoxesEndsTheStreamWithStoppedAndReadsNoMoreBoxes() {
    var game = world();
    var stopping = new AtomicBoolean();
    var routes = Fixtures.routes(game, stopping::get, StreamTrace.NONE);
    var boxes = List.of(new Snapshot.Area(0, 0, 1, 1), new Snapshot.Area(5, 0, 1, 1));
    Reply reply = routes.handle(Fixtures.post("/v1/snapshot/stream", request(OVERWORLD, boxes)));
    FrameSource source = reply.stream().orElseThrow();

    FrameSource.Line first = source.next().orElseThrow();
    stopping.set(true);
    FrameSource.Line last = source.next().orElseThrow();

    assertEquals(boxes.get(0), frame(first.text()).box());
    var failed = assertInstanceOf(StreamEnd.Failed.class, end(last.text()));
    assertEquals(1, failed.frames());
    assertEquals(StreamEnd.Code.STOPPED, failed.failure().code());
    assertEquals(List.of(), failed.failure().places());
    assertFalse(game.questions().contains("recordOf 5,0"));
  }

  @Test
  void aReadThatFailsWhileTheServerIsStoppingIsAStopAndNotAFault() {
    var stopping = new AtomicBoolean();
    // The flag turns while the box is read: the game fails the read once it can no longer run it.
    var game =
        world()
            .failCalls(
                "readChunk",
                () -> {
                  stopping.set(true);
                  return new IllegalStateException("the server is stopping");
                },
                1);
    var routes = Fixtures.routes(game, stopping::get, StreamTrace.NONE);
    Reply reply =
        routes.handle(
            Fixtures.post(
                "/v1/snapshot/stream", request(OVERWORLD, new Snapshot.Area(0, 0, 1, 1))));

    var failed =
        assertInstanceOf(
            StreamEnd.Failed.class, end(reply.stream().orElseThrow().next().orElseThrow().text()));

    assertEquals(StreamEnd.Code.STOPPED, failed.failure().code());
    assertEquals(List.of(), failed.failure().places(), "a stop names no place");
  }

  @Test
  void theChunksOfAFrameListTheCoordinatesOfItsBox() {
    var game = world();
    var routes = Fixtures.routes(game);

    List<String> lines =
        drain(
            routes.handle(
                Fixtures.post(
                    "/v1/snapshot/stream", request(OVERWORLD, new Snapshot.Area(-1, 2, 2, 2)))));

    List<ChunkPos> order = frame(lines.get(0)).chunks().stream().map(SnapshotChunk::chunk).toList();
    assertEquals(
        List.of(new ChunkPos(-1, 2), new ChunkPos(0, 2), new ChunkPos(-1, 3), new ChunkPos(0, 3)),
        order);
  }
}
