package org.assemblyengine.sync.protocol;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/// Runs every case under `engine/conformance/fixtures/sync-protocol` against the wire models.
///
/// Each case is a request and the mod's answer. Every valid answer must read and write back to the
/// same bytes, a 2xx by the model of its route and any other by [Refusal], whose code must carry
/// the case's status. Every request body must read, and write back to the same bytes, unless the
/// case's answer is 400: then the body is refused with that answer's code and places. Messages are
/// the mod's words, so they are not compared.
///
/// The cases are found by listing the directories and the status and route of each by its row in
/// the fixture index, so a new case runs without a change here, and a missing row or an empty
/// directory fails. The `conformance` task declares the fixture tree as an input, so a fixture-only
/// change reruns this class.
class SyncProtocolConformanceTest {
  private static final Path FIXTURES = Path.of("..", "conformance", "fixtures", "sync-protocol");
  private static final String INDEX = "README.md";
  private static final String CASES_HEADING = "## Cases";

  /// A case as the fixture index lists it.
  private record Listed(Route route, int status) {}

  @TestFactory
  Stream<DynamicTest> answers() throws IOException {
    return cases()
        .map(fixture ->
            dynamicTest(
                fixture.name(),
                () -> {
                  byte[] answer = Files.readAllBytes(fixture.directory().resolve("response.json"));

                  assertAnswerRoundTrips(fixture.listed(), answer);
                }));
  }

  @TestFactory
  Stream<DynamicTest> requests() throws IOException {
    return cases()
        .filter(fixture -> Files.isRegularFile(fixture.directory().resolve("request.json")))
        .map(fixture ->
            dynamicTest(
                fixture.name(),
                () -> {
                  byte[] request = Files.readAllBytes(fixture.directory().resolve("request.json"));
                  byte[] answer = Files.readAllBytes(fixture.directory().resolve("response.json"));

                  if (fixture.listed().route() == Route.PUT_PROTECTIONS) {
                    assertProtectionsFollowAnswer(request, answer, fixture.listed().status());
                  } else {
                    assertRequestFollowsAnswer(request, answer, fixture.listed().status());
                  }
                }));
  }

  @TestFactory
  Stream<DynamicTest> everyRouteHasAnAnswerOfEachKind() throws IOException {
    List<Fixture> fixtures = cases().toList();

    // The snapshot stream has a fixture directory of its own, which the sync-core conformance test
    // of the stream runs.
    return Stream.of(Route.values())
        .filter(route -> route != Route.SNAPSHOT_STREAM)
        .map(route ->
            dynamicTest(
                route.name(),
                () -> {
                  boolean ok = false;
                  boolean refused = false;
                  for (Fixture fixture : fixtures) {
                    if (fixture.listed().route() == route) {
                      ok |= fixture.listed().status() < 300;
                      refused |= fixture.listed().status() >= 400;
                    }
                  }

                  assertTrue(ok, route + " has no case answered 2xx");
                  assertTrue(refused, route + " has no case answered with a refusal");
                }));
  }

  private static void assertAnswerRoundTrips(Listed listed, byte[] answer) {
    if (listed.status() >= 400) {
      Refusal refusal = accepted(Refusal.read(answer, listed.route()));
      assertEquals(listed.status(), refusal.code().status());
      assertArrayEquals(answer, refusal.toBytes());
      return;
    }
    switch (listed.route()) {
      case INFO -> assertArrayEquals(answer, accepted(Info.read(answer)).toBytes());
      case REGISTRY -> assertArrayEquals(answer, accepted(Registry.read(answer)).toBytes());
      case SNAPSHOT -> assertArrayEquals(answer, accepted(Snapshot.read(answer)).toBytes());
      case PUT_PROTECTIONS ->
          assertArrayEquals(answer, accepted(ProtectionList.read(answer)).toBytes());
      case CREATE_TRANSACTION, GET_TRANSACTION, RESTORE_TRANSACTION ->
          assertArrayEquals(answer, accepted(TransactionState.read(answer)).toBytes());
      case SNAPSHOT_STREAM ->
          throw new AssertionError("a case of this directory cannot answer the snapshot stream");
    }
  }

  private static void assertRequestFollowsAnswer(byte[] request, byte[] answer, int status) {
    Parsed<TransactionRequest> parsed = TransactionRequest.read(request);
    if (status != 400) {
      TransactionRequest model = accepted(parsed);
      assertArrayEquals(request, model.toBytes());
      if (status == 202) {
        assertAcceptedAnswerEchoes(model, accepted(TransactionState.read(answer)));
      }
      return;
    }
    Refusal expected = accepted(Refusal.read(answer, Route.CREATE_TRANSACTION));
    Refusal refusal = assertInstanceOf(Parsed.Invalid.class, parsed).refusal();
    assertEquals(expected.code(), refusal.code());
    assertEquals(expected.places(), refusal.places());
    assertEquals(expected.unlisted(), refusal.unlisted());
  }

  // A protection list reads and writes back to its bytes unless its answer is 400. A 400 is the
  // model's refusal, or, for a list that matches the schema, the refusal naming its inverted boxes.
  // A 200 echoes the list.
  private static void assertProtectionsFollowAnswer(byte[] request, byte[] answer, int status) {
    Parsed<ProtectionList> parsed = ProtectionList.read(request);
    if (status != 400) {
      ProtectionList model = accepted(parsed);
      assertArrayEquals(request, model.toBytes());
      assertTrue(model.inverted().isEmpty(), "a list that is not refused 400 has no inverted box");
      if (status == 200) {
        assertArrayEquals(request, answer);
      }
      return;
    }
    Refusal expected = accepted(Refusal.read(answer, Route.PUT_PROTECTIONS));
    if (parsed instanceof Parsed.Accepted<ProtectionList> list) {
      assertEquals(RefusalCode.INVALID_MEMBERS, expected.code());
      assertEquals(list.value().inverted(), expected.places());
      assertEquals(0, expected.unlisted());
      return;
    }
    Refusal refusal = assertInstanceOf(Parsed.Invalid.class, parsed).refusal();
    assertEquals(expected.code(), refusal.code());
    assertEquals(expected.places(), refusal.places());
    assertEquals(expected.unlisted(), refusal.unlisted());
  }

  // An accepted transaction echoes the request's key and purpose, is queued
  // with nothing written, and counts the request's cells.
  private static void assertAcceptedAnswerEchoes(
      TransactionRequest request, TransactionState state) {
    assertEquals(request.key(), state.key());
    assertEquals(request.purpose(), state.purpose());
    assertEquals(request.cellCount(), state.cells());
    assertEquals(0, state.written());
    assertInstanceOf(Progress.Queued.class, state.progress());
  }

  private static <T> T accepted(Parsed<T> parsed) {
    if (parsed instanceof Parsed.Invalid<T> invalid) {
      throw new AssertionError("refused: " + invalid.refusal());
    }
    return ((Parsed.Accepted<T>) parsed).value();
  }

  /// A case: its name, its directory and its row of the fixture index.
  private record Fixture(String name, Path directory, Listed listed) {}

  // The case directories in name order, each with its row. A directory with no row, a row with no
  // directory, and too few cases are failures: a run that checked nothing would pass by default.
  private static Stream<Fixture> cases() throws IOException {
    Map<String, Listed> listed = index();
    var fixtures = new ArrayList<Fixture>();

    List<Path> directories;
    try (Stream<Path> children = Files.list(FIXTURES)) {
      directories = children.filter(Files::isDirectory).sorted().toList();
    }

    for (Path directory : directories) {
      String name = directory.getFileName().toString();
      assertNotNull(listed.get(name), name + " has no row in " + INDEX);
      fixtures.add(new Fixture(name, directory, listed.get(name)));
    }

    assertEquals(
        listed.keySet().size(), fixtures.size(), "a row of " + INDEX + " has no directory");
    assertFalse(fixtures.isEmpty(), "there are no cases under " + FIXTURES);

    return fixtures.stream();
  }

  // The rows of the table under `## Cases`: a case, its request line and its status.
  private static Map<String, Listed> index() throws IOException {
    List<String> lines = Files.readAllLines(FIXTURES.resolve(INDEX), StandardCharsets.UTF_8);
    var listed = new TreeMap<String, Listed>();
    boolean inCases = false;
    for (String line : lines) {
      if (line.startsWith("## ")) {
        inCases = line.equals(CASES_HEADING);
      } else if (inCases && line.startsWith("| `")) {
        String[] cells = line.split("\\|", -1);
        String name = codeSpan(cells[1]);
        listed.put(name, new Listed(route(codeSpan(cells[2])), Integer.parseInt(cells[3].strip())));
      }
    }

    assertFalse(listed.isEmpty(), INDEX + " lists no cases");
    return listed;
  }

  private static String codeSpan(String cell) {
    String text = cell.strip();
    assertTrue(text.startsWith("`") && text.endsWith("`"), "not a code span: " + cell);
    return text.substring(1, text.length() - 1);
  }

  // The route a request line such as `GET /v1/transactions/tx-1234` names.
  private static Route route(String requestLine) {
    String[] parts = requestLine.split(" ", 2);
    String path = parts[1].split("\\?", 2)[0];
    if (parts[0].equals("POST") && path.endsWith("/restore")) {
      assertTrue(path.startsWith("/v1/transactions/"), requestLine);
      return Route.RESTORE_TRANSACTION;
    }
    if (parts[0].equals("POST")) {
      assertEquals("/v1/transactions", path);
      return Route.CREATE_TRANSACTION;
    }
    if (parts[0].equals("PUT")) {
      assertEquals("/v1/protections", path);
      return Route.PUT_PROTECTIONS;
    }
    assertEquals("GET", parts[0], requestLine);
    return switch (path) {
      case "/v1/info" -> Route.INFO;
      case "/v1/registry" -> Route.REGISTRY;
      case "/v1/snapshot" -> Route.SNAPSHOT;
      default -> {
        assertTrue(path.startsWith("/v1/transactions/"), requestLine);
        yield Route.GET_TRANSACTION;
      }
    };
  }
}
