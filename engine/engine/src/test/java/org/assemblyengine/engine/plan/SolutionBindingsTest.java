package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.layout.ElementScope;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The table records declared consumers of whole files, not names inferred from their paths.
class SolutionBindingsTest {
  private static final String LOCAL = "data/solved/one.answer";
  private static final ElementScope SCOPE = ElementScope.of("bay");
  private static final EditorResult.Source BYTES = new EditorResult.Source(new byte[] {1, 2, 3});
  private static final Fingerprint DIGEST = Fingerprint.of(BYTES.bytes());

  @Test
  void onlyTheApplicableRowsEnterTheModelAndTheirConsumersMustMatch(@TempDir Path root)
      throws IOException {
    Files.createDirectories(root.resolve("bay/data/solved"));
    Files.createDirectories(root.resolve(".ae-world/bindings"));
    Files.writeString(root.resolve("world.ae"), "world hall { format = 2 language = 1 }");
    Files.writeString(
        root.resolve("bay/assembly.ae"),
        "assembly bay { dimension = \"minecraft:overworld\" "
            + "bounds = { min = [0,0,0] max = [1,1,1] } }");
    Files.writeString(
        root.resolve(".ae-world/format.json"), "{\"features\":[],\"format\":2,\"world\":\"hall\"}");
    Files.write(root.resolve("bay").resolve(LOCAL), BYTES.bytes());
    var layout = WorldLayout.open(root);
    var result = capture("", LOCAL);
    var elements = result.bound().orElseThrow().elements();
    var extensions =
        elements.stream()
            .map(element ->
                new Site.Extension(
                    element.name(),
                    element.start(),
                    element.component(),
                    element.kind(),
                    Map.of("shape", new Site.MemberValue.DataFileValue(LOCAL)),
                    Map.of()))
            .toList();
    var site =
        new Site(layout.dimension(), layout.bounds(), List.of(), extensions, List.of(), List.of());
    var binding =
        new EditorResult.SolvedBinding(
            result.metadata().orElseThrow(),
            List.of(),
            new EditorResult.SiteConstraints(new EditorResult.Box(0, 0, 0, 1, 1, 1), Map.of()),
            elements,
            List.of());
    var data = org.assemblyengine.engine.language.SolvedFiles.capture(layout, List.of());
    var table = root.resolve(".ae-world/bindings/bay.json");
    var paths = List.of("bay/" + LOCAL);
    var original = ModelHash.read(layout, paths);
    assertEquals(
        Set.of(LOCAL), SolutionBindings.check(layout, site, binding, data.bytes()).stale());
    var expected = SolutionBindings.project(SCOPE, result).orElseThrow();
    Files.write(table, CanonicalJson.write(expected));
    var captured = SolutionBindings.capture(layout, data);
    var checked = SolutionBindings.check(layout, site, binding, captured.bytes());
    assertTrue(checked.stale().isEmpty());
    assertEquals(
        List.of(new Site.ModelFile(".ae-world/bindings/bay.json", Fingerprint.of(expected).text())),
        checked.model());
    var hash = ModelHash.read(layout, paths);
    assertTrue(hash.isPresent());
    assertTrue(!hash.equals(original));
    var row = java.util.Objects.requireNonNull(expected.members().get(LOCAL));
    Files.write(
        table, CanonicalJson.write(new JsonObject(Map.of(LOCAL, row, "data/solved/other", row))));
    assertEquals(hash, ModelHash.read(layout, paths));
    Files.write(
        table,
        CanonicalJson.write(
            new JsonObject(
                Map.of(
                    LOCAL,
                    new JsonObject(
                        Map.of(
                            "file",
                            new JsonString(DIGEST.text()),
                            "bindings",
                            new JsonArray(List.of(pair("bay.first", "shape")))))))));
    assertEquals(checked, SolutionBindings.check(layout, site, binding, captured.bytes()));
    var updated = SolutionBindings.capture(layout, data);
    assertEquals(
        Set.of(LOCAL), SolutionBindings.check(layout, site, binding, updated.bytes()).stale());
    assertTrue(!hash.equals(ModelHash.read(layout, paths)));
  }

  @Test
  void groupsAllSolvedConsumersAndKeepsTheSameIdentityAfterMoving() {
    var expected =
        new JsonObject(
            Map.of(
                LOCAL,
                new JsonObject(
                    Map.of(
                        "file", new JsonString(DIGEST.text()),
                        "bindings",
                            new JsonArray(
                                List.of(
                                    pair("bay.first", "shape"), pair("bay.second", "shape")))))));
    assertEquals(Optional.of(expected), SolutionBindings.project(SCOPE, capture("", LOCAL)));
    assertEquals(
        Optional.of(expected), SolutionBindings.project(SCOPE, capture("bay.", "bay/" + LOCAL)));
  }

  @Test
  void cannotClaimAnUnboundFileOrAnInputWhoseBytesHaveChanged() {
    var input = capture("", LOCAL);
    var bound = input.bound().orElseThrow();
    var orphan = new EditorResult.Input("data", "data/solved/unused", Optional.of(DIGEST.digits()));
    assertTrue(SolutionBindings.project(SCOPE, inputs(input, List.of(orphan))).isEmpty());
    var changed = new EditorResult.Input("data", LOCAL, Optional.of("0".repeat(64)));
    assertTrue(SolutionBindings.project(SCOPE, inputs(input, List.of(changed))).isEmpty());
    assertTrue(SolutionBindings.project(SCOPE, inputs(input, List.of())).isEmpty());
    assertEquals(1, bound.inputs().size());
  }

  @Test
  void checksLibraryConsumersWithoutCopyingTheirEntriesIntoTheAssemblyTable() {
    String library = ".ae/libraries/" + "a".repeat(64) + "/" + LOCAL;
    assertEquals(
        Optional.of(new JsonObject(Map.of())),
        SolutionBindings.project(SCOPE, capture("", library)));
  }

  private static JsonArray pair(String name, String member) {
    return new JsonArray(List.of(new JsonString(name), new JsonString(member)));
  }

  private static EditorResult inputs(EditorResult result, List<EditorResult.Input> inputs) {
    var bound = result.bound().orElseThrow();
    var changed =
        new EditorResult.Bound(
            inputs,
            bound.elements(),
            Optional.empty(),
            List.of(),
            Optional.empty(),
            bound.authoring());
    return new EditorResult(
        List.of(),
        Map.of(),
        List.of(),
        Optional.of(inputs),
        result.metadata(),
        Optional.of(changed),
        result.status());
  }

  /// Two solved consumers and an ordinary data member that also reads the same file.
  private static EditorResult capture(String prefix, String path) {
    var kind =
        new EditorResult.Kind(
            "fixture.parts",
            "sample",
            Map.of("shape", "DATA_FILE", "raw", "DATA_FILE"),
            List.of(),
            List.of(),
            Optional.empty(),
            Set.of(),
            Map.of(),
            Map.of(),
            Optional.of(Set.of("shape")),
            Map.of(),
            EditorResult.Presentation.EMPTY);
    var metadata = new EditorResult.Metadata(List.of(kind), Map.of(), List.of());
    var first = prefix + "first";
    var second = prefix + "second";
    var source = new Place.Position("part.ae", 1, 1);
    var elements =
        List.of(second, first).stream()
            .map(name ->
                new EditorResult.Element(
                    name,
                    kind.name(),
                    kind.component(),
                    source,
                    source,
                    source,
                    source,
                    Optional.empty(),
                    Optional.empty()))
            .toList();
    var digests =
        Map.of(
            first,
            new EditorResult.Source(new byte[32]),
            second,
            new EditorResult.Source(new byte[32]));
    var authoring =
        new EditorResult.AuthoringCapture(
            Map.of(path, BYTES),
            Map.of(first, Map.of("shape", path, "raw", path), second, Map.of("shape", path)),
            digests,
            digests);
    var inputs = List.of(new EditorResult.Input("data", path, Optional.of(DIGEST.digits())));
    var bound =
        new EditorResult.Bound(
            inputs,
            elements,
            Optional.empty(),
            List.of(),
            Optional.empty(),
            Optional.of(authoring));
    var absent = new EditorResult.Stored.Unselected();
    return new EditorResult(
        List.of(),
        Map.of(),
        List.of(),
        Optional.of(inputs),
        Optional.of(metadata),
        Optional.of(bound),
        new EditorResult.Status(absent, absent, List.of()));
  }
}
