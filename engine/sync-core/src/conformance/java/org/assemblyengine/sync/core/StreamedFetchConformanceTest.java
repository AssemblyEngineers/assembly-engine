package org.assemblyengine.sync.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.sync.core.game.ChunkRecord;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Parsed;
import org.assemblyengine.sync.protocol.Route;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.sync.protocol.SnapshotStreamRequest;
import org.assemblyengine.sync.protocol.StreamEnd;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/// Runs the cases of `engine/conformance/fixtures/streamed-fetch` that a conformance test of the
/// mod runs, as the README of that directory asks: it sends each request and expects the status and
/// body of a refusal, the lines of a stream and the steps the mod takes.
///
/// A stream case that the mod writes is replayed from the lines of the case: the server holds the
/// chunks those lines give, or the ones `sources.json` gives, and the lines the mod writes must be
/// the case's bytes. A failure's message is the mod's own words, so only its code, count and places
/// are compared. The cases that the engine reads, the ones that hold a stream a faulty mod writes,
/// are the engine's to run, and each is named below so that a new case cannot go unrun.
class StreamedFetchConformanceTest {
  private static final Path FIXTURES = Path.of("..", "conformance", "fixtures", "streamed-fetch");
  private static final int MAX_BODY = 67_108_864;
  // A look that comes before a write is done adds a "stalled" step to the trace, so no look here is
  // short enough for a busy machine to reach it on a write that is only slow. A case in which the
  // client blocks a write on purpose can afford a few half-second looks; the others wait ten
  // seconds for a look that a write that goes well never needs.
  private static final StreamTimings GIVES_UP_ON_A_BLOCKED_WRITE =
      new StreamTimings(Duration.ofMillis(1500), Duration.ofMillis(500));
  private static final StreamTimings WAITS_FOR_A_BLOCKED_WRITE =
      new StreamTimings(Duration.ofSeconds(60), Duration.ofMillis(500));
  private static final StreamTimings NEVER_LOOKS =
      new StreamTimings(Duration.ofMinutes(1), Duration.ofSeconds(10));

  private static final Set<String> MOD_STREAMS =
      Set.of(
          "stream-one-box",
          "stream-ticks-equal",
          "biomes-order",
          "biomes-source",
          "end-failed-fault",
          "end-failed-first-box",
          "end-failed-stopped",
          "stream-corridor");

  private static final Set<String> ENGINE_STREAMS =
      Set.of(
          "complete-short",
          "cut-mid-line",
          "end-count-high",
          "end-count-low",
          "end-failed-count-wrong",
          "end-failed-trailing",
          "end-invalid",
          "end-invalid-count-wrong",
          "end-then-silence",
          "frame-biome-runs-short",
          "frame-biomes-on-unsafe",
          "frame-chunk-order",
          "frame-chunks-before-order",
          "frame-extra",
          "frame-members-before-chunks",
          "frame-no-biomes",
          "frame-not-canonical",
          "frame-other-dimension",
          "frame-out-of-order",
          "frame-out-of-order-no-biomes",
          "frame-padded",
          "no-end-frame",
          "stalled",
          "trailing-bytes");

  private static byte[] file(String name, String file) throws IOException {
    return Files.readAllBytes(FIXTURES.resolve(name).resolve(file));
  }

  private static String text(String name, String file) throws IOException {
    return new String(file(name, file), StandardCharsets.UTF_8);
  }

  private static <T> T accepted(Parsed<T> parsed) {
    return ConformanceFixtures.accepted(parsed);
  }

  /// The case directories of a kind, from the README's table of cases.
  private static List<String> casesOfKind(String kind) throws IOException {
    var names = new ArrayList<String>();
    boolean inCases = false;
    for (String line : Files.readAllLines(FIXTURES.resolve("README.md"), StandardCharsets.UTF_8)) {
      if (line.startsWith("## ")) {
        inCases = line.equals("## Cases");
      } else if (inCases && line.startsWith("| `")) {
        String[] cells = line.split("\\|", -1);
        if (cells[2].strip().equals("`" + kind + "`")) {
          names.add(cells[1].strip().replace("`", ""));
        }
      }
    }
    return names;
  }

  private static Request post(byte[] body, boolean withKey) {
    return new Request(
        "POST",
        "/v1/snapshot/stream",
        "",
        withKey ? "Bearer " + ConformanceFixtures.KEY : "",
        ByteBuffer.wrap(body));
  }

  // ---- refusals

  @TestFactory
  Stream<DynamicTest> everyRefusalIsAnsweredAsTheCaseSays() throws IOException {
    return casesOfKind("refusal").stream()
        .map(name -> dynamicTest(name, () -> assertRefused(name)));
  }

  private static void assertRefused(String name) throws IOException {
    int status = Integer.parseInt(text(name, "status.txt").strip());
    // A body over the limit is too large to keep, so its case has no file for it.
    byte[] request =
        Files.exists(FIXTURES.resolve(name).resolve("request.json"))
            ? file(name, "request.json")
            : new byte[MAX_BODY + 1];
    FixtureWorld.Fault fault =
        name.equals("refusal-fault") ? FixtureWorld.Fault.DIMENSIONS : FixtureWorld.Fault.NONE;
    var mod = ConformanceFixtures.mod(fault, FixtureWorld.Terrain.READY, List.of(), Journal::force);

    Reply reply = mod.routes().handle(post(request, status != 401));

    ConformanceFixtures.assertSameRefusal(
        file(name, "response.json"), reply, Route.SNAPSHOT_STREAM);
    assertEquals(status, reply.status());
    assertTrue(reply.stream().isEmpty(), "a refused request is never a stream");
  }

  // ---- streams

  @TestFactory
  Stream<DynamicTest> everyStreamTheModWritesIsWrittenAsTheCaseSays() {
    return MOD_STREAMS.stream().sorted().map(name -> dynamicTest(name, () -> assertStreamed(name)));
  }

  private static void assertStreamed(String name) throws Exception {
    SnapshotStreamRequest request =
        accepted(SnapshotStreamRequest.read(file(name, "request.json")));
    List<String> expected = lines(name);
    StreamEnd end = accepted(StreamEnd.read(bytes(expected.get(expected.size() - 1))));
    List<Snapshot> frames = frames(expected);
    var stopping = new AtomicBoolean();
    var mod =
        ConformanceFixtures.mod(
            worldOf(name, request, frames, end), stopping::get, StreamTrace.NONE);

    Reply reply = mod.routes().handle(post(file(name, "request.json"), true));
    List<String> written = new ArrayList<>();
    FrameSource source = reply.stream().orElseThrow();
    for (Optional<FrameSource.Line> line = source.next(); line.isPresent(); line = source.next()) {
      written.add(line.get().text());
      if (end instanceof StreamEnd.Failed failed
          && failed.failure().code() == StreamEnd.Code.STOPPED
          && written.size() == failed.frames()) {
        // The server begins to stop once the frames before the stop are out.
        stopping.set(true);
      }
    }

    assertEquals(expected.size(), written.size(), "the lines");
    for (int i = 0; i < frames.size(); i++) {
      assertEquals(expected.get(i) + "\n", written.get(i), "frame " + (i + 1));
    }
    StreamEnd actual =
        accepted(StreamEnd.read(bytes(written.get(written.size() - 1).stripTrailing())));
    assertSameEnd(end, actual);
  }

  /// The answer to `GET /v1/snapshot` is the case's bytes, from a server whose `ok` chunk is the
  /// one the case gives and whose `unsafe` chunk has a neighbor that is not full.
  @Test
  void theSnapshotGetCaseIsAnsweredAsTheCaseSays() throws Exception {
    byte[] expected = file("snapshot-get", "response.json");
    Snapshot snapshot = accepted(Snapshot.read(expected));
    var request = new SnapshotStreamRequest(snapshot.dimension(), List.of(snapshot.box()));
    var mod =
        ConformanceFixtures.mod(
            worldOf("snapshot-get", request, List.of(snapshot), new StreamEnd.Complete(1)),
            () -> false,
            StreamTrace.NONE);

    Reply reply =
        mod.routes()
            .handle(
                new Request(
                    "GET",
                    "/v1/snapshot",
                    text("snapshot-get", "query.txt").strip(),
                    "Bearer " + ConformanceFixtures.KEY));

    assertEquals(200, reply.status());
    assertEquals(new String(expected, StandardCharsets.UTF_8), reply.body());
  }

  /// A failure's message is the mod's own words, so two end frames are the same when everything
  /// else about them is.
  private static void assertSameEnd(StreamEnd expected, StreamEnd actual) {
    if (expected instanceof StreamEnd.Failed failed) {
      var other = (StreamEnd.Failed) actual;
      assertEquals(failed.frames(), other.frames());
      assertEquals(failed.failure().code(), other.failure().code());
      assertEquals(failed.failure().places(), other.failure().places());
      assertEquals(failed.failure().unlisted(), other.failure().unlisted());
    } else {
      assertEquals(expected, actual);
    }
  }

  private static List<String> lines(String name) throws IOException {
    String body = text(name, "response.ndjson");
    assertTrue(body.endsWith("\n"), "every line ends in a line feed");
    return List.of(body.substring(0, body.length() - 1).split("\n", -1));
  }

  private static byte[] bytes(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }

  private static List<Snapshot> frames(List<String> lines) {
    var frames = new ArrayList<Snapshot>();
    for (String line : lines.subList(0, lines.size() - 1)) {
      frames.add(accepted(Snapshot.read(bytes(line))));
    }
    return frames;
  }

  /// The server the case is answered by: it holds what the frames of the case give for the chunks
  /// they list, or what `sources.json` gives, and the chunk the failure arose in breaks.
  private static StreamWorld worldOf(
      String name, SnapshotStreamRequest request, List<Snapshot> frames, StreamEnd end)
      throws IOException {
    var records = new HashMap<ChunkPos, ChunkRecord>();
    var held = new HashMap<ChunkPos, StreamWorld.Held>();
    var ticks = new ArrayList<Long>();
    var listed = new HashSet<ChunkPos>();
    var okChunks = new ArrayList<ChunkPos>();
    for (Snapshot frame : frames) {
      ticks.add(frame.tick());
      for (SnapshotChunk chunk : frame.chunks()) {
        listed.add(chunk.chunk());
        if (chunk instanceof SnapshotChunk.Ok ok) {
          okChunks.add(ok.chunk());
          held.put(ok.chunk(), heldOf(ok));
        }
      }
    }
    for (Snapshot frame : frames) {
      for (SnapshotChunk chunk : frame.chunks()) {
        if (chunk instanceof SnapshotChunk.Missing missing) {
          records.putAll(recordsOf(missing, listed, okChunks));
        }
      }
    }
    if (Files.exists(FIXTURES.resolve(name).resolve("sources.json"))) {
      held.putAll(sources(name, request));
    }

    var failing = new HashSet<ChunkPos>();
    if (end instanceof StreamEnd.Failed failed && failed.failure().code() == StreamEnd.Code.FAULT) {
      var box = request.boxes().get((int) failed.frames());
      failing.add(new ChunkPos(box.cx(), box.cz()));
    }
    var sizes = new ArrayList<Integer>();
    request.boxes().forEach(box -> sizes.add(box.countX() * box.countZ()));
    return new StreamWorld(records, held, failing, sizes, ticks.isEmpty() ? List.of(0L) : ticks);
  }

  private static StreamWorld.Held heldOf(SnapshotChunk.Ok ok) {
    var biomes = ok.biomes().orElseThrow();
    return new StreamWorld.Held(ok.palette(), ok.runs(), biomes.palette(), biomes.runs());
  }

  /// The records that make a chunk the way a frame lists it. A chunk is `unsafe` when its record is
  /// full and a neighbor's is not, so one neighbor that no `ok` chunk has as a neighbor is made not
  /// full.
  private static Map<ChunkPos, ChunkRecord> recordsOf(
      SnapshotChunk.Missing chunk, Set<ChunkPos> listed, List<ChunkPos> okChunks) {
    ChunkPos at = chunk.chunk();
    return switch (chunk.status()) {
      case UNGENERATED -> Map.of(at, ChunkRecord.ABSENT);
      case UNREADABLE -> Map.of(at, ChunkRecord.UNREADABLE);
      case UNSAFE -> Map.of(freeNeighbor(at, listed, okChunks), ChunkRecord.ABSENT);
    };
  }

  private static ChunkPos freeNeighbor(ChunkPos at, Set<ChunkPos> listed, List<ChunkPos> okChunks) {
    for (int dz = -1; dz <= 1; dz++) {
      for (int dx = -1; dx <= 1; dx++) {
        var candidate = new ChunkPos(at.cx() + dx, at.cz() + dz);
        boolean free = !candidate.equals(at) && !listed.contains(candidate);
        for (ChunkPos ok : okChunks) {
          free &= Math.abs(ok.cx() - candidate.cx()) > 1 || Math.abs(ok.cz() - candidate.cz()) > 1;
        }
        if (free) {
          return candidate;
        }
      }
    }
    throw new AssertionError("no neighbor of " + at + " can be not full without breaking another");
  }

  /// The chunks `sources.json` gives, each made of a block that fills it and the biomes of its
  /// default and its spots, from the held copy when the chunk has one and from the record
  /// otherwise.
  private static Map<ChunkPos, StreamWorld.Held> sources(String name, SnapshotStreamRequest request)
      throws IOException {
    var chunks = new HashMap<ChunkPos, StreamWorld.Held>();
    var root =
        (JsonObject) ((ReadResult.Accepted) CanonicalJson.read(file(name, "sources.json"))).value();
    int height = request.dimension().equals("minecraft:overworld") ? 384 : 256;
    for (JsonValue entry : ((JsonArray) root.members().get("chunks")).elements()) {
      var source = (JsonObject) entry;
      var at = (JsonArray) source.members().get("chunk");
      JsonValue copy =
          source.members().containsKey("held")
              ? source.members().get("held")
              : source.members().get("record");
      chunks.put(
          new ChunkPos(integer(at.elements().get(0)), integer(at.elements().get(1))),
          made((JsonObject) copy, height));
    }
    return chunks;
  }

  private static StreamWorld.Held made(JsonObject copy, int height) {
    String block = ((JsonString) copy.members().get("block")).value();
    String fallback = ((JsonString) copy.members().get("default")).value();
    var biomes = new String[4 * height];
    Arrays.fill(biomes, fallback);
    for (JsonValue spot : ((JsonArray) copy.members().get("spots")).elements()) {
      var object = (JsonObject) spot;
      var cell = ((JsonArray) object.members().get("at")).elements();
      int x = integer(cell.get(0));
      int y = integer(cell.get(1));
      int z = integer(cell.get(2));
      biomes[(y * 4 + z) * 4 + x] = ((JsonString) object.members().get("biome")).value();
    }

    var palette = new ArrayList<String>();
    var runs = new ArrayList<SnapshotChunk.Run>();
    for (String biome : biomes) {
      int index = palette.indexOf(biome);
      if (index < 0) {
        index = palette.size();
        palette.add(biome);
      }
      var last = runs.isEmpty() ? null : runs.get(runs.size() - 1);
      if (last != null && last.paletteIndex() == index) {
        runs.set(runs.size() - 1, new SnapshotChunk.Run(index, last.count() + 1));
      } else {
        runs.add(new SnapshotChunk.Run(index, 1));
      }
    }
    return new StreamWorld.Held(
        List.of(new Content.Plain(block, Map.of())),
        List.of(new SnapshotChunk.Run(0, 256L * height)),
        palette,
        runs);
  }

  private static int integer(JsonValue value) {
    return (int) ((JsonInteger) value).value();
  }

  // ---- traces

  /// A connection the client controls: from a line on, its writes block, or the client closes it
  /// the ordinary way, with a FIN. The system takes the first write after a FIN, and the client's
  /// reset in answer to it fails the next, so the mod learns of the close one write late.
  private static final class Client extends OutputStream {
    private final int blocksAtLine;
    private final int closesAfter;
    private final CountDownLatch stalled = new CountDownLatch(1);
    private final AtomicInteger lines = new AtomicInteger();
    private final AtomicInteger writes = new AtomicInteger();

    /// A client that blocks at the line given (0 for never), and closes after taking the writes
    /// given (0 for never).
    Client(int blocksAtLine, int closesAfter) {
      this.blocksAtLine = blocksAtLine;
      this.closesAfter = closesAfter;
    }

    @Override
    public void write(int b) throws IOException {
      write(new byte[] {(byte) b}, 0, 1);
    }

    @Override
    public void write(byte[] bytes, int from, int length) throws IOException {
      int next = lines.get() + 1;
      if (closesAfter > 0 && writes.incrementAndGet() > closesAfter + 1) {
        throw new IOException("the client reset the connection");
      }
      if (next == blocksAtLine) {
        stalled.countDown();
        try {
          new CountDownLatch(1).await();
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          throw new IOException("the write was interrupted", e);
        }
      }
      for (int i = from; i < from + length; i++) {
        if (bytes[i] == '\n') {
          lines.incrementAndGet();
        }
      }
    }
  }

  @TestFactory
  Stream<DynamicTest> everyTraceIsFollowedAsTheCaseSays() throws IOException {
    return casesOfKind("trace").stream().map(name -> dynamicTest(name, () -> assertTraced(name)));
  }

  private static void assertTraced(String name) throws Exception {
    SnapshotStreamRequest request =
        accepted(SnapshotStreamRequest.read(file(name, "request.json")));
    var failing = new HashSet<ChunkPos>();
    if (name.equals("trace-failed")) {
      var second = request.boxes().get(1);
      failing.add(new ChunkPos(second.cx(), second.cz()));
    }
    var sizes = new ArrayList<Integer>();
    request.boxes().forEach(box -> sizes.add(box.countX() * box.countZ()));
    var world =
        new StreamWorld(
            Map.of(), Map.of(), failing, sizes, Collections.nCopies(sizes.size(), 1_728_000L));
    var stopping = new AtomicBoolean();
    var trace = Collections.synchronizedList(new ArrayList<String>());
    var mod = ConformanceFixtures.mod(world, stopping::get, trace::add);
    Reply reply = mod.routes().handle(post(file(name, "request.json"), true));
    Client client =
        switch (name) {
          case "trace-slow-client", "trace-stop-while-stalled" -> new Client(2, 0);
          // The client closes while the second box is read, having taken the first frame.
          case "trace-cancel-during-read" -> new Client(0, 1);
          // The client closes after the second frame.
          case "trace-cancel-between-frames" -> new Client(0, 2);
          default -> new Client(0, 0);
        };
    ExecutorService writers = Executors.newCachedThreadPool();
    try {
      if (name.equals("trace-stop-while-stalled")) {
        writers.execute(() -> {
          try {
            client.stalled.await();
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
          }
          stopping.set(true);
        });
      }
      var timings =
          switch (name) {
            case "trace-stop-while-stalled" -> WAITS_FOR_A_BLOCKED_WRITE;
            case "trace-slow-client" -> GIVES_UP_ON_A_BLOCKED_WRITE;
            default -> NEVER_LOOKS;
          };

      new StreamWriter(client, writers, timings, stopping::get, trace::add)
          .run(reply.stream().orElseThrow());
    } finally {
      writers.shutdownNow();
    }

    assertEquals(Files.readAllLines(FIXTURES.resolve(name).resolve("trace.txt")), trace);
  }

  // ---- the directory

  @Test
  void everyCaseOfTheDirectoryIsRunOrSaidToBeTheEngines() throws IOException {
    var onDisk = new TreeSet<String>();
    try (Stream<Path> children = Files.list(FIXTURES)) {
      children
          .filter(Files::isDirectory)
          .forEach(directory -> onDisk.add(directory.getFileName().toString()));
    }
    var accountedFor = new LinkedHashSet<String>();
    accountedFor.addAll(casesOfKind("refusal"));
    accountedFor.addAll(casesOfKind("trace"));
    accountedFor.addAll(casesOfKind("snapshot"));
    accountedFor.addAll(casesOfKind("registry"));
    accountedFor.addAll(casesOfKind("version"));
    accountedFor.addAll(casesOfKind("stored-snapshot"));
    accountedFor.addAll(casesOfKind("stored-registry"));
    accountedFor.addAll(MOD_STREAMS);
    accountedFor.addAll(ENGINE_STREAMS);

    assertEquals(new TreeSet<>(onDisk), new TreeSet<>(accountedFor));
    var streams = new TreeSet<String>();
    Stream.of(MOD_STREAMS, ENGINE_STREAMS).forEach(streams::addAll);
    assertEquals(new TreeSet<>(casesOfKind("stream")), streams);
  }
}
