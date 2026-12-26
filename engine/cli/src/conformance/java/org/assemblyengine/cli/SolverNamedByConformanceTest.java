package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.engine.editor.EditorResult.SolveState;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/// Runs the `solver-named-by` cases: each lays a site with the fixture components installed, takes
/// the checkpoint a language server makes of it, and asks who names the target through the problem
/// that a solve of the tunnel `main` is given.
class SolverNamedByConformanceTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String ANSWER = "answer";
  private static final String TARGET = "main";
  private static final String NAMED_BY = "namedBy";

  @TempDir Path temporary;

  @TestFactory
  List<DynamicTest> aSolverIsGivenTheNamesOfTheElementsThatNameItsTarget() throws IOException {
    return cases("answers", this::answers);
  }

  @TestFactory
  List<DynamicTest> aSolveRecordsWhoItWasToldNamesItsTarget() throws IOException {
    return cases("recorded", this::recorded);
  }

  @TestFactory
  List<DynamicTest> aSavedSolveFollowsWhoNamesItsTarget() throws IOException {
    return cases("replay", this::replay);
  }

  @TestFactory
  List<DynamicTest> aMalformedRecordIsInvalid() throws IOException {
    return cases("invalid", this::invalid);
  }

  /// What one case does with its line.
  @FunctionalInterface
  private interface Check {
    void run(JsonNode row) throws Exception;
  }

  private List<DynamicTest> cases(String directory, Check check) throws IOException {
    var lines =
        Files.readAllLines(QuerySite.NAMED.cases().resolve(directory).resolve("cases.jsonl"));
    assertFalse(lines.isEmpty());
    return lines.stream()
        .map(JSON::readTree)
        .map(row -> DynamicTest.dynamicTest(row.path("id").asString(), () -> check.run(row)))
        .toList();
  }

  private void answers(JsonNode row) throws Exception {
    var problem = problem(site(row));
    var asked = row.get("ask");
    Name member = asked.isNull() ? null : new Name(asked.asString());
    if (row.has("throws")) {
      assertEquals("NullPointerException", row.get("throws").asString());
      assertThrows(NullPointerException.class, () -> problem.namedBy(member));
      return;
    }

    var names = problem.namedBy(member);
    assertEquals(strings(row.get("gives")), names.stream().map(Name::text).toList());
    var one = new Name(TARGET);
    assertThrows(UnsupportedOperationException.class, () -> names.add(one));
    assertThrows(UnsupportedOperationException.class, () -> names.clear());
    for (String other : strings(row.path("notNamed"))) {
      assertThrows(IllegalArgumentException.class, () -> problem.named(new Name(other)));
    }
  }

  private void recorded(JsonNode row) throws Exception {
    var site = site(row);
    var silent = problem(site).context(new Name(ANSWER));
    var problem = problem(site);
    for (String asked : strings(row.get("asks"))) {
      problem.namedBy(new Name(asked));
    }

    var context = (ObjectNode) JSON.readTree(problem.context(new Name(ANSWER)));
    assertEquals(row.get(NAMED_BY), context.get(NAMED_BY), context::toString);
    context.remove(NAMED_BY);
    assertEquals(
        new String(silent, StandardCharsets.UTF_8), JSON.writeValueAsString(context), "the rest");
  }

  private void replay(JsonNode row) throws Exception {
    var before = site(row);
    var problem = problem(before);
    for (String asked : strings(row.get("asks"))) {
      problem.namedBy(new Name(asked));
    }
    var also = strings(row.path("also"));
    for (String query : also) {
      ask(problem, query);
    }
    var context = problem.context(new Name(ANSWER));
    var recorded = JSON.readTree(context);
    for (String query : also) {
      assertTrue(recorded.has(query), recorded::toString);
    }

    var accepted = before.solved(TARGET, solved(problem, context));
    assertState("current", accepted, row);
    assertState(row.get("state").asString(), accepted.changed(row.get("after")), row);
  }

  /// Makes another query of the design, whose record stands beside the namers in the context.
  private void ask(WorkerProblem problem, String query) throws IOException {
    switch (query) {
      case "ownBlocks" -> {
        problem.captureStore(temporary.toRealPath(), "fixture.named", Map.of());
        problem.ownBlocks(List.of(new Position(3, 1, 2)));
      }
      case "peers" -> problem.peers(new Name("tunnel"));
      case "protections" -> problem.protections();
      default -> throw new IllegalArgumentException(query);
    }
  }

  private void invalid(JsonNode row) throws Exception {
    var files = JSON.createObjectNode();
    files.put(
        "fits.ae",
        """
        fit bank {
          at = { min = [3, 1, 2] max = [3, 1, 2] }
          fits = main
        }

        road lane {
          at = { min = [4, 1, 2] max = [4, 1, 2] }
          fits = [main]
          on = [main]
        }
        """);
    var change = JSON.createObjectNode();
    change.set("files", files);
    var before = QuerySite.base(QuerySite.NAMED).changed(change);
    var problem = problem(before);
    problem.namedBy(new Name("fits"));
    var context = (ObjectNode) JSON.readTree(problem.context(new Name(ANSWER)));
    // The member keeps its place, so the context stays canonical but for what the case changes.
    context.set(NAMED_BY, row.get(NAMED_BY));
    var bytes = JSON.writeValueAsString(context).getBytes(StandardCharsets.UTF_8);

    var accepted = before.solved(TARGET, solved(problem, bytes));
    assertState(row.get("state").asString(), accepted, row);
  }

  private static QuerySite site(JsonNode row) throws IOException {
    return QuerySite.base(QuerySite.NAMED).changed(row);
  }

  /// The problem that a solve of the tunnel is given on the site, from a checkpoint of its own.
  private WorkerProblem problem(QuerySite site) throws Exception {
    Path root = temporary.toRealPath();
    site.lay(root);
    var checkpoint = WorkerListFixtures.checkpoint(root, QuerySite.inputs());
    var selection = WorkerSolve.select(checkpoint, "fixture.named", new Name("bore"), TARGET);
    var ready = assertInstanceOf(WorkerSolve.Selection.Ready.class, selection, selection::toString);
    return ready.solve().problem();
  }

  /// A solved file as the fixture lowerer takes one, which starts with the target's digest.
  private static byte[] solved(WorkerProblem problem, byte[] context) {
    var digest = problem.element().digest();
    var payload = new byte[digest.remaining()];
    digest.get(payload);
    return Engine.solvedEnvelope(context, payload);
  }

  /// Compares the state an editor compile gives the target's saved answer, with the stored snapshot
  /// and without one.
  private void assertState(String state, QuerySite site, JsonNode row) throws Exception {
    Path root = temporary.toRealPath();
    site.lay(root);
    var expected = SolveState.valueOf(state.toUpperCase(Locale.ROOT));
    var inputs = QuerySite.inputs();
    assertEquals(expected, state(root, inputs), row::toString);
    // The cells an own-block query asked about are world reads, which only a snapshot confirms.
    if (strings(row.path("also")).contains("ownBlocks")) return;

    Path snapshots = root.resolve(".ae/snapshots");
    try (var stored = Files.list(snapshots)) {
      for (Path file : stored.toList()) Files.delete(file);
    }
    var without = new EditorInputs(Optional.empty(), inputs.registry());
    assertEquals(expected, state(root, without), row::toString);
  }

  private static SolveState state(Path root, EditorInputs inputs) throws Exception {
    var result = new Engine(root).compileForEditor(inputs, Map.of());
    var element =
        result.bound().orElseThrow(() -> new AssertionError(result.findings())).elements().stream()
            .filter(candidate -> candidate.name().equals(TARGET))
            .findFirst()
            .orElseThrow(() -> new AssertionError(result.findings()));
    return Objects.requireNonNull(element.solved().get(ANSWER), () -> result.findings().toString());
  }

  private static List<String> strings(JsonNode array) {
    var strings = new ArrayList<String>();
    array.forEach(item -> strings.add(item.asString()));
    return strings;
  }
}
