package org.assemblyengine.engine.plan;

import static org.assemblyengine.engine.plan.SolverInputSites.text;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.plan.InheritanceCase.View;
import org.assemblyengine.engine.plan.element.SolvedData;
import org.assemblyengine.engine.solve.PeerAreaIntersections.Query;
import org.assemblyengine.engine.solve.PeerQueries;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/// Replays the fixture's saved rows without a worker, including cases where the old and new values
/// agree. Only the current declaration and captured design determine the result.
class InheritanceConformanceTest {
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"));
  private static final String MEMBER = "route";
  private static final byte[] PAYLOAD = HexFormat.of().parseHex("0041454a4f42444154ff");

  @TestFactory
  List<DynamicTest> replay() throws IOException {
    var cases = InheritanceCase.cases();
    assertFalse(cases.isEmpty());
    return cases.stream()
        .flatMap(test ->
            test.views().stream()
                .map(view ->
                    DynamicTest.dynamicTest(test.id() + " " + view, () -> check(test, view))))
        .toList();
  }

  /// The peer question has the same answer throughout. Keep the group evidence independent of the
  /// inheritance row so that a changed setting default alone cannot hide a missed redirect.
  private static void check(InheritanceCase test, View view) {
    var before = test.binding(false, view);
    var after = test.binding(true, view);
    String target = InheritanceCase.target(view);
    var observations = new LinkedHashMap<String, JsonValue>();
    observations.put("settingDefaults", new JsonArray(List.of()));
    if (view == View.PEER) {
      var peers = new PeerQueries(before, "fixture.near", target);
      peers.ask("trace");
      observations.put("peers", peers.observation().orElseThrow());
    }
    if (test.saved() != JsonNull.NULL) observations.put("inheritance", test.saved());
    var context =
        SolvedContext.of(
            before,
            target,
            MEMBER,
            new JsonObject(observations),
            EditorResult.ProtectionsRead.ASKED,
            view == View.PEER ? Set.of("a") : Set.of());
    var saved = SolvedData.read(SolvedData.write(context, PAYLOAD)).orElseThrow();
    assertArrayEquals(PAYLOAD, saved.payload());
    assertTrue(SolvedContext.matches(before, target, MEMBER, saved));
    assertEquals(test.current(), SolvedContext.matches(after, target, MEMBER, saved));

    // An old envelope can lack just the evidence of the omitted declaration.
    var fields =
        new LinkedHashMap<>(
            ((JsonObject) ((ReadResult.Accepted) CanonicalJson.read(context)).value()).members());
    fields.remove("inheritance");
    var legacy =
        SolvedData.read(SolvedData.write(CanonicalJson.write(new JsonObject(fields)), PAYLOAD))
            .orElseThrow();
    boolean eligible =
        test.saved() instanceof JsonArray(var rows)
            && (rows.isEmpty() || ((JsonArray) rows.getFirst()).elements().get(2) != JsonNull.NULL);
    assertEquals(!eligible, SolvedContext.matches(before, target, MEMBER, legacy));
  }

  /// Only a returned view can expose an omitted width, even when the name is known.
  @Test
  void inheritanceFollowsViewsRatherThanMembership() throws IOException {
    var test = InheritanceCase.cases().getFirst();
    var before = test.binding(false, View.PEER);
    var after = test.binding(true, View.PEER);
    for (var question : List.of("names", "missing", "empty", "lookup", "near")) {
      var peers = new PeerQueries(before, "fixture.near", "b");
      switch (question) {
        case "names" -> assertEquals(List.of("a"), peers.names("trace"));
        case "missing" -> assertTrue(peers.lookup("trace", "absent").isEmpty());
        case "empty" -> assertTrue(peers.near("reader", new Query(List.of())).isEmpty());
        case "lookup" -> assertTrue(peers.lookup("trace", "a").isPresent());
        case "near" ->
            assertEquals(
                1,
                peers
                    .near("trace", new Query(List.of(new EditorResult.Box(0, 0, 0, 1, 1, 1))))
                    .size());
        default -> throw new AssertionError(question);
      }
      boolean view = question.equals("lookup") || question.equals("near");
      assertEquals(view ? Set.of("a") : Set.of(), peers.viewNames());
      var rows = new LinkedHashMap<>(peers.selections());
      if (view) rows.put("inheritance", test.saved());
      var context =
          SolvedContext.of(
              before,
              "b",
              MEMBER,
              new JsonObject(rows),
              EditorResult.ProtectionsRead.ASKED,
              peers.viewNames());
      var saved = SolvedData.read(SolvedData.write(context, PAYLOAD)).orElseThrow();
      assertEquals(peers.viewNames(), saved.peerViewNames());
      assertTrue(SolvedContext.matches(before, "b", MEMBER, saved));
      assertEquals(!view, SolvedContext.matches(after, "b", MEMBER, saved), question);
    }
  }

  /// A valid address that loses its element, declaration or scope becomes stale.
  @Test
  void lossOfScopeAndDeclaration() throws IOException {
    var test = InheritanceCase.cases().getFirst();
    var named = test.binding(false, View.NAMED);
    var unlinked = test.binding(false, View.PEER);
    var context =
        SolvedContext.of(
            named,
            "b",
            MEMBER,
            new JsonObject(Map.of("inheritance", test.saved())),
            EditorResult.ProtectionsRead.ASKED);
    var saved = SolvedData.read(SolvedData.write(context, PAYLOAD)).orElseThrow();
    assertTrue(SolvedContext.matches(named, "b", MEMBER, saved));
    assertFalse(SolvedContext.matches(unlinked, "b", MEMBER, saved));
    var missing =
        new EditorResult.SolvedBinding(
            named.metadata(),
            named.uses(),
            named.constraints(),
            named.elements().stream().filter(element -> element.name().equals("b")).toList(),
            named.settings());
    assertFalse(SolvedContext.matches(missing, "b", MEMBER, saved));
    var metadata =
        new EditorResult.Metadata(
            named.metadata().kinds().stream().filter(k -> k.name().equals("reader")).toList(),
            Map.of(),
            List.of(),
            named.metadata().groups());
    var undeclared =
        new EditorResult.SolvedBinding(
            metadata, named.uses(), named.constraints(), named.elements(), named.settings());
    assertFalse(SolvedContext.matches(undeclared, "b", MEMBER, saved));
  }

  /// Checks the migration examples byte for byte before inspecting their current binding.
  @Test
  void framingAndLegacyOmissions() throws IOException {
    var path = FIXTURES.resolve("solver-peers-near/files.jsonl");
    var cases = Files.readAllLines(path).stream().map(SolverInputSites::parse).toList();
    var original = InheritanceCase.cases().getFirst().binding(false, View.TARGET);
    for (var test : cases) {
      var row = test.members();
      var context = (JsonObject) row.get("context");
      if (context.members().keySet().stream().anyMatch(key -> key.startsWith("peer"))) continue;
      byte[] bytes = CanonicalJson.write(context);
      String id = text(row.get("id"));
      assertEquals(((JsonInteger) row.get("size")).value(), bytes.length, id);
      var file = SolvedData.write(bytes, PAYLOAD);
      var saved = SolvedData.read(file).orElseThrow();
      assertArrayEquals(PAYLOAD, saved.payload());
      if (id.equals("unchanged")) {
        var sample = Files.readString(FIXTURES.resolve("solve/envelope.hex")).strip();
        assertEquals(sample, HexFormat.of().formatHex(file));
        continue;
      }
      var binding = migration(original, id.equals("legacy-written"));
      assertEquals(
          text(row.get("new")).equals("current"),
          SolvedContext.matches(binding, "a", MEMBER, saved),
          id);
    }
  }

  /// The migration example declares just small, supplied by an explicit setting of 3.
  private static EditorResult.SolvedBinding migration(
      EditorResult.SolvedBinding original, boolean written) {
    var group =
        new EditorResult.Group(
            "fixture.near",
            "style",
            Map.of("small", "INTEGER"),
            Set.of("small"),
            Map.of(),
            Map.of());
    var metadata =
        new EditorResult.Metadata(original.metadata().kinds(), Map.of(), List.of(), List.of(group));
    var target = original.elements().getFirst();
    var at = target.start();
    var block =
        new EditorResult.Setting(
            "style",
            "fixture.near",
            at,
            at,
            Map.of("small", new EditorResult.Value(new JsonInteger(3), at, at)));
    var element =
        new EditorResult.Element(
            "a",
            "trace",
            "fixture.near",
            at,
            at,
            at,
            at,
            Optional.empty(),
            Optional.empty(),
            written
                ? Map.of("width", new EditorResult.Value(new JsonInteger(8), at, at))
                : Map.of());
    return new EditorResult.SolvedBinding(
        metadata, original.uses(), original.constraints(), List.of(element), List.of(block));
  }

  /// New evidence can be empty, but malformed paths, types and values fail before replay.
  @Test
  void malformedEvidenceIsInvalid() {
    String source = "[\"fixture.near\",\"style\",\"small\"]";
    String scalar = "[[\"a\",\"width\"],\"INTEGER\"," + source + ",3]";
    String indexed = "[[\"a\",\"parts\",2,\"width\"],\"INTEGER\"," + source + ",3]";
    String later = indexed.replace(",2,", ",10,");
    assertTrue(read("[]").isPresent());
    assertTrue(read("[" + indexed + "," + later + "," + scalar + "]").isPresent());
    assertTrue(read("[[[\"a\",\"width\"],\"INTEGER\",null,null]]").isPresent());
    for (String rows :
        List.of(
            "null",
            "{}",
            "[null]",
            "[" + scalar + "," + scalar + "]",
            "[" + scalar + "," + indexed + "]",
            "[" + later + "," + indexed + "]",
            "[" + indexed + "," + indexed.replace("small", "large") + "]",
            "[" + scalar.replace(",\"width\"", "") + "]",
            "[" + scalar.replace(source, "null") + "]",
            "[" + scalar.replace(source, "[\"fixture.near\",\"small\"]") + "]",
            "[" + scalar.replace("fixture.near", "BAD") + "]",
            "[" + scalar.replace("style", "not-a-name") + "]",
            "[" + scalar.replace("width", "9") + "]",
            "[" + scalar.replace("INTEGER", "BOX") + "]",
            "[" + scalar.replace("INTEGER", "DATA_FILE") + "]",
            "[" + scalar.replace(",3]", ",\"3\"]") + "]",
            "[" + scalar.replace(",3]", ",3,4]") + "]",
            "[" + scalar.replace("INTEGER", "CHOICE").replace(",3]", ",-1]") + "]",
            "[" + scalar.replace("INTEGER", "CHOICE").replace(",3]", ",2147483648]") + "]",
            "[" + scalar.replace("INTEGER", "NUMBER").replace(",3]", ",[4,2]]") + "]",
            "[" + scalar.replace("INTEGER", "NUMBER").replace(",3]", ",[1,0]]") + "]",
            "[" + scalar.replace("INTEGER", "NUMBER").replace(",3]", ",[1,-2]]") + "]",
            "[" + indexed.replace(",2,", ",\"2\",") + "]",
            "[" + indexed.replace(",2,", ",-1,") + "]",
            "[" + indexed.replace(",2,", ",2147483648,") + "]",
            "[" + indexed.replace(",2,", ",null,") + "]",
            "[" + indexed.replace(",2,", ",1.5,") + "]",
            "[" + indexed.replace(",2,", ",") + "]",
            "[" + indexed.replace(",2,", ",2,3,") + "]",
            "[" + indexed.replace(",2,\"width\"", ",\"width\",2") + "]")) {
      assertTrue(read(rows).isEmpty(), rows);
    }
  }

  private static Optional<SolvedData.Envelope> read(String rows) {
    var context =
        "{\"bounds\":[[0,0,0],[1,1,1]],\"groups\":[],\"inheritance\":"
            + rows
            + ",\"member\":\"route\",\"protections\":[]}";
    return SolvedData.read(SolvedData.write(context.getBytes(StandardCharsets.UTF_8), PAYLOAD));
  }
}
