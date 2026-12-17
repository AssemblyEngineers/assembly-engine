package org.assemblyengine.engine.store;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.sync.ModProtocol;
import org.assemblyengine.engine.sync.Servers;
import org.assemblyengine.engine.sync.SyncStream;
import org.assemblyengine.sync.protocol.Parsed;
import org.assemblyengine.sync.protocol.SnapshotStreamRequest;
import org.assemblyengine.world.snapshot.StoredSnapshot;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/// Runs the cases of `engine/conformance/fixtures/streamed-fetch` that the engine reads: what a
/// fetch makes of the answer to `GET /v1/info`, with the finding it ends with or none when it goes
/// on, and for each stream, the ones a mod writes among them, the frames the engine stores and the
/// finding it ends with. The stream is read by the reader a tiled fetch uses, with no rule of the
/// fetch beside those of the stream. The stored files are run by their own test. It fails when the
/// directory holds no case of either kind it runs.
class StreamedFetchEngineConformanceTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "streamed-fetch");
  private static final String KEY = "c3RvcmUta2V5LWZvci1maXh0dXJlcw==";
  // A stream that stays open is read for this long before the reader gives up on it. The first line
  // counts from the request, so the time leaves room for a loaded agent to connect.
  private static final Duration IDLE = Duration.ofSeconds(1);

  @TestFactory
  Stream<DynamicTest> everyVersionCase() throws IOException {
    List<String> cases = casesOfKind("version");
    assertFalse(cases.isEmpty(), "the streamed fetch fixtures hold no version case");
    return cases.stream().map(name -> dynamicTest(name, () -> version(name)));
  }

  @TestFactory
  Stream<DynamicTest> everyStreamTheEngineReads() throws IOException {
    List<String> cases = casesOfKind("stream");
    assertFalse(cases.isEmpty(), "the streamed fetch fixtures hold no stream");
    return cases.stream().map(name -> dynamicTest(name, () -> stream(name)));
  }

  // ---- the protocol of the mod

  private void version(String name) throws Exception {
    int status =
        Files.exists(path(name, "status.txt"))
            ? Integer.parseInt(text(name, "status.txt").strip())
            : 200;
    try (StreamingMod mod = StreamingMod.start()) {
      mod.info(status, Files.readAllBytes(path(name, "response.json")));

      Optional<Finding> found = ModProtocol.check(server(mod));

      // A mod whose info is accepted is asked for its snapshot next, and the finding is none.
      List<String> expected = optionalLines(path(name, "findings.txt"));
      assertEquals(expected, found.map(finding -> List.of(line(finding))).orElse(List.of()));
      assertEquals(1, mod.requests().size(), "the check sends the info and nothing else");
    }
  }

  // ---- the stream

  private void stream(String name) throws Exception {
    try (StreamingMod mod = StreamingMod.start()) {
      boolean open = Files.exists(path(name, "ending.txt"));
      mod.stream(
          200,
          List.of(Files.readAllBytes(path(name, "response.ndjson"))),
          open ? StreamingMod.Ending.HOLD_OPEN : StreamingMod.Ending.CLOSE);

      byte[] request = Files.readAllBytes(path(name, "request.json"));
      var parsed = (Parsed.Accepted<SnapshotStreamRequest>) SnapshotStreamRequest.read(request);
      var stored = new ArrayList<String>();
      var reader =
          new FrameReader(
              parsed.value().dimension(), parsed.value().boxes(), new Recording(stored));

      Optional<Finding> found;
      Optional<SyncStream> opened =
          SyncStream.open(server(mod), "/v1/snapshot/stream", request, IDLE);
      try (SyncStream answer = opened.orElseThrow()) {
        found = reader.read(answer);
      }

      assertArrayEquals(request, mod.streamRequests().getFirst(), "the request of the case");
      assertEquals(optionalLines(path(name, "stored.txt")), stored, "stored.txt");
      List<String> expected = optionalLines(path(name, "findings.txt"));
      assertEquals(expected, found.map(finding -> List.of(line(finding))).orElse(List.of()));
    }
  }

  /// Takes every frame the reader accepts, as the fingerprint of the bytes of its line, and adds no
  /// rule of its own to those of the stream.
  private record Recording(List<String> stored) implements FrameReader.Frames {
    @Override
    public Optional<Cause> refuses(StoredSnapshot frame) {
      return Optional.empty();
    }

    @Override
    public void accept(StoredSnapshot frame, byte[] bytes) {
      stored.add("sha256:" + StoreReader.digest(bytes));
    }
  }

  private static Servers.Server server(StreamingMod mod) {
    return new Servers.Server(mod.port(), KEY, false, List.of());
  }

  /// A finding as `findings.txt` holds it: the code, the cause, a path and a position, each `-`
  /// when the finding has none.
  private static String line(Finding finding) {
    String place = finding.place() instanceof Place.WholeFile file ? file.path() : "-";
    return finding.code().text() + " " + finding.cause().text() + " " + place + " -";
  }

  /// The case directories of a kind, from the README's table of cases.
  private static List<String> casesOfKind(String kind) throws IOException {
    var names = new ArrayList<String>();
    boolean inCases = false;
    for (String line : lines(FIXTURES.resolve("README.md"))) {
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

  /// The lines of a file a case leaves out when it is empty.
  private static List<String> optionalLines(Path file) throws IOException {
    return Files.exists(file) ? lines(file) : List.of();
  }

  private static Path path(String name, String file) {
    return FIXTURES.resolve(name).resolve(file);
  }

  private static String text(String name, String file) throws IOException {
    return Files.readString(path(name, file), StandardCharsets.UTF_8);
  }

  private static List<String> lines(Path file) throws IOException {
    return Files.readString(file, StandardCharsets.UTF_8).lines().toList();
  }
}
