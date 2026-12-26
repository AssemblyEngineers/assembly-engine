package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.assemblyengine.authoring.kernel.KernelElement;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.engine.editor.EditorResult.SolveState;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.serve.ToolBinding;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/// Runs the `solver-peers` cases: each lays a site with the fixture components installed, takes the
/// checkpoint a language server makes of it, and asks the peers through the problem that a solve of
/// the case's target is given.
class SolverPeersConformanceTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String ANSWER = "answer";

  @TempDir Path temporary;

  @TestFactory
  List<DynamicTest> aSolverIsGivenThePeersOfAKind() throws IOException {
    return cases("answers", this::answers);
  }

  @TestFactory
  List<DynamicTest> aPeerReadsAsANamedElementWithoutItsFiles() throws IOException {
    return cases("members", this::members);
  }

  @TestFactory
  List<DynamicTest> aSolveRecordsThePeersItAskedAbout() throws IOException {
    return cases("recorded", this::recorded);
  }

  @TestFactory
  List<DynamicTest> aSavedSolveFollowsTheDesignOfItsPeers() throws IOException {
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
        Files.readAllLines(QuerySite.PEERS.cases().resolve(directory).resolve("cases.jsonl"));
    assertFalse(lines.isEmpty());
    return lines.stream()
        .map(JSON::readTree)
        .map(row -> DynamicTest.dynamicTest(row.path("id").asString(), () -> check.run(row)))
        .toList();
  }

  private void answers(JsonNode row) throws Exception {
    var solve = solve(QuerySite.base(QuerySite.PEERS).changed(row), row);
    var asked = row.get("ask");
    Name kind = asked.isNull() ? null : new Name(asked.asString());
    if (row.has("throws")) {
      assertThrows(refusal(row), () -> solve.problem().peers(kind));
      return;
    }

    var peers = solve.problem().peers(kind);
    assertEquals(strings(row.get("gives")), peers.stream().map(p -> p.name().text()).toList());
    var one = solve.problem().element();
    assertThrows(UnsupportedOperationException.class, () -> peers.add(one));
    assertThrows(UnsupportedOperationException.class, () -> peers.clear());
  }

  private void members(JsonNode row) throws Exception {
    var solve = solve(QuerySite.base(QuerySite.PEERS).changed(row), row);
    for (JsonNode read : row.get("reads")) {
      String where = read.toString();
      String name = read.path("peer").asString();
      if (read.path("from").asString("peers").equals("named")) {
        if (read.has("throws")) {
          assertThrows(refusal(read), () -> read(solve.problem().named(new Name(name)), read));
        } else {
          assertGives(solve, solve.problem().named(new Name(name)), name, read);
        }
        continue;
      }

      Element peer = peer(solve.problem().peers(new Name(row.get("kind").asString())), name);
      if (read.has("throws")) {
        assertThrows(refusal(read), () -> read(peer, read), where);
      } else {
        assertGives(solve, peer, name, read);
      }
    }
  }

  /// Compares a read with the case's value, where `own` stands for the digest of the element's own
  /// members as the compile worked it out.
  private static void assertGives(Solve solve, Element element, String name, JsonNode read) {
    JsonNode expected = read.get("gives");
    if (expected.isString() && expected.asString().equals("own")) {
      var own = solve.binding().facts().authoring().orElseThrow().own().get(name);
      expected = JSON.valueToTree(HexFormat.of().formatHex(own.bytes()));
    }
    // By text, since a number parsed from a case and one a read returns are nodes of two types.
    JsonNode given = JSON.valueToTree(read(element, read));
    assertEquals(expected.toString(), given.toString(), read.toString());
  }

  private void recorded(JsonNode row) throws Exception {
    var solve = solve(QuerySite.base(QuerySite.PEERS).changed(row), row);
    for (JsonNode asked : row.get("asks")) {
      solve.problem().peers(new Name(asked.asString()));
    }
    for (JsonNode asked : row.path("refused")) {
      var kind = new Name(asked.asString());
      assertThrows(IllegalArgumentException.class, () -> solve.problem().peers(kind));
    }

    var context = JSON.readTree(solve.problem().context(new Name(ANSWER)));
    assertEquals(row.get("peers"), context.get("peers"), () -> context.toString());
  }

  private void replay(JsonNode row) throws Exception {
    var before = QuerySite.base(QuerySite.PEERS).changed(row);
    var solve = solve(before, row);
    ask(solve, row);
    var context = solve.problem().context(new Name(ANSWER));

    var accepted = before.solved(target(row), solved(solve, context));
    assertState("current", accepted, row);
    assertState(row.get("state").asString(), accepted.changed(row.get("after")), row);
  }

  private void invalid(JsonNode row) throws Exception {
    var before = QuerySite.base(QuerySite.PEERS).changed(row);
    var solve = solve(before, row);
    ask(solve, row);
    var context = (ObjectNode) JSON.readTree(solve.problem().context(new Name(ANSWER)));
    var peers = row.get("peers").deepCopy();
    spelled(peers, solve.binding());
    // The member keeps its place, so the context stays canonical but for what the case changes.
    context.set("peers", peers);
    var bytes = JSON.writeValueAsString(context).getBytes(StandardCharsets.UTF_8);

    var accepted = before.solved(target(row), solved(solve, bytes));
    assertState(row.get("state").asString(), accepted, row);
  }

  /// Puts in place of each `$name` the own digest of the element of that name.
  private static void spelled(JsonNode node, ToolBinding binding) {
    for (int i = 0; i < node.size(); i++) {
      JsonNode child = node.get(i);
      if (child.isString() && child.asString().startsWith("$")) {
        var own = own(binding, child.asString().substring(1));
        ((ArrayNode) node).set(i, JSON.valueToTree(own));
      } else {
        spelled(child, binding);
      }
    }
  }

  private static String own(ToolBinding binding, String element) {
    var own = binding.facts().authoring().orElseThrow().own().get(element);
    return HexFormat.of().formatHex(Objects.requireNonNull(own, element).bytes());
  }

  /// The checkpoint of a laid site and the problem a solve of the case's target is given.
  private record Solve(ToolBinding binding, WorkerProblem problem) {}

  private Solve solve(QuerySite site, JsonNode row) throws Exception {
    Path root = temporary.toRealPath();
    site.lay(root);
    var checkpoint = WorkerListFixtures.checkpoint(root, QuerySite.inputs());
    var named = row.path("solver");
    String component = named.isMissingNode() ? "fixture.peers" : named.get(0).asString();
    var solver = new Name(named.isMissingNode() ? "deck" : named.get(1).asString());
    var selection = WorkerSolve.select(checkpoint, component, solver, target(row));
    var ready =
        assertInstanceOf(WorkerSolve.Selection.Ready.class, selection, () -> selection + " " + row);
    return new Solve(ready.solve().binding(), ready.solve().problem());
  }

  private static String target(JsonNode row) {
    return row.path("target").asString("main");
  }

  /// Asks what the case's solver asks and reads what it reads of the answers.
  private static void ask(Solve solve, JsonNode row) {
    for (JsonNode asked : row.get("asks")) {
      solve.problem().peers(new Name(asked.asString()));
    }
    for (JsonNode read : row.path("reads")) {
      var peers = solve.problem().peers(new Name(read.path("kind").asString()));
      read(peer(peers, read.path("peer").asString()), read);
    }
  }

  /// A solved file as the fixture lowerer takes one, which starts with the target's digest.
  private static byte[] solved(Solve solve, byte[] context) {
    var digest = solve.problem().element().digest();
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
    assertEquals(expected, state(root, inputs, target(row)), row::toString);

    Path snapshots = root.resolve(".ae/snapshots");
    try (var stored = Files.list(snapshots)) {
      for (Path file : stored.toList()) Files.delete(file);
    }
    var without = new EditorInputs(Optional.empty(), inputs.registry());
    assertEquals(expected, state(root, without, target(row)), row::toString);
  }

  private static SolveState state(Path root, EditorInputs inputs, String target) throws Exception {
    var result = new Engine(root).compileForEditor(inputs, Map.of());
    var element =
        result.bound().orElseThrow(() -> new AssertionError(result.findings())).elements().stream()
            .filter(candidate -> candidate.name().equals(target))
            .findFirst()
            .orElseThrow(() -> new AssertionError(result.findings()));
    return Objects.requireNonNull(element.solved().get(ANSWER), () -> result.findings().toString());
  }

  private static Element peer(List<Element> peers, String name) {
    return peers.stream()
        .filter(peer -> peer.name().text().equals(name))
        .findFirst()
        .orElseThrow(() -> new AssertionError("no peer " + name));
  }

  /// One read of an element, as a value that compares with the JSON of the case.
  private static Object read(Element element, JsonNode read) {
    var member = read.has("member") ? new Name(read.get("member").asString()) : null;
    int index = read.path("index").asInt(0);
    return switch (read.get("read").asString()) {
      case "name" -> element.name().text();
      case "has" -> element.has(member);
      case "box" -> corners(element.box(member));
      case "integer" -> element.integer(member);
      case "integerOrDefault" -> element.integerOrDefault(declared(element, member));
      case "integerOrSetting" -> element.integerOrSetting(declared(element, member));
      case "element" -> element.element(member).text();
      case "elementAt" -> element.element(member, index).text();
      case "count" -> element.count(member);
      case "dataFile" -> text(element.dataFile(member));
      case "dataFileOrDefault" -> text(element.dataFileOrDefault(declared(element, member)));
      case "dataFileDigest" -> hex(element.dataFileDigest(member));
      case "kit" -> element.kit(member).sections().getFirst().text();
      case "kitOrDefault" ->
          element.kitOrDefault(declared(element, member)).sections().getFirst().text();
      case "digestOf" -> hex(element.digestOf(member));
      case "digestOfAt" -> hex(element.digestOf(member, index));
      case "digest" -> hex(element.digest());
      default -> throw new IllegalArgumentException(read.toString());
    };
  }

  private static Member declared(Element element, Name member) {
    return ((KernelElement) element)
        .members().stream()
            .filter(candidate -> candidate.name().equals(member))
            .findFirst()
            .orElseThrow();
  }

  private static List<List<Long>> corners(Box box) {
    return List.of(corner(box.min()), corner(box.max()));
  }

  private static List<Long> corner(Position at) {
    return List.of(at.x(), at.y(), at.z());
  }

  private static String text(ByteBuffer bytes) {
    return StandardCharsets.UTF_8.decode(bytes.duplicate()).toString();
  }

  private static String hex(ByteBuffer digest) {
    var bytes = new byte[digest.remaining()];
    digest.duplicate().get(bytes);
    return HexFormat.of().formatHex(bytes);
  }

  private static Class<? extends RuntimeException> refusal(JsonNode row) {
    return switch (row.get("throws").asString()) {
      case "IllegalArgumentException" -> IllegalArgumentException.class;
      case "IllegalStateException" -> IllegalStateException.class;
      case "NullPointerException" -> NullPointerException.class;
      default -> throw new IllegalArgumentException(row.toString());
    };
  }

  private static List<String> strings(JsonNode array) {
    var strings = new ArrayList<String>();
    array.forEach(item -> strings.add(item.asString()));
    return strings;
  }
}
