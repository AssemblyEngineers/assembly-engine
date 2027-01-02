package org.assemblyengine.cli;

import static org.assemblyengine.cli.FieldNamesCompatibilityConformanceTest.FIXTURES;
import static org.assemblyengine.cli.FieldNamesCompatibilityConformanceTest.component;
import static org.assemblyengine.cli.FieldNamesCompatibilityConformanceTest.install;
import static org.assemblyengine.cli.FieldNamesCompatibilityConformanceTest.planner;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.editor.EditorQuery;
import org.assemblyengine.engine.language.explain.EditorQueries;
import org.assemblyengine.engine.language.explain.Explainer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Check open names against the kits and definitions used by the selected assembly.
class FieldNamesKitsConformanceTest {
  private static final String DESIGN = "bay/sound.ae";
  private static final String KIT = "bay/data/names.aekit";
  @TempDir Path temporary;

  private Path installSite() throws Exception {
    var root = temporary.toRealPath();
    install(root, component("Checked", "0.5.33"), "kits");
    var library = new TreeMap<String, byte[]>();
    library.put(
        "library.json", "{\"uses\":[\"fixture.presence\"]}".getBytes(StandardCharsets.UTF_8));
    library.put("colors.ae", "sample shade { alias = jade }".getBytes(StandardCharsets.UTF_8));
    library.put("data/default.aekit", Files.readAllBytes(FIXTURES.resolve("default.aekit")));
    var id = QuerySite.libraryIn(root.resolve(".ae-world"), library);
    var lock = root.resolve("world.lock");
    Files.writeString(
        lock,
        Files.readString(lock)
            .replace(
                "\"libraries\":{}", "\"libraries\":{\"fixture.colors\":\"" + id.text() + "\"}"));
    Files.createDirectories(root.resolve("bay/data"));
    Files.copy(FIXTURES.resolve("names.aekit"), root.resolve(KIT));
    Files.writeString(
        root.resolve("bay/data/ignored.aekit"),
        "kit unused { version = 1 roles = { ghost = \"minecraft:stone\" } legend = {} }");
    return root;
  }

  @Test
  void openWordsUseTheEffectiveKitsAndOnlyDefinitionsInTheMatchingScope() throws Exception {
    var root = installSite();
    var editor = planner(root).editor(StaleRun.inputs(root), Map.of());
    var warnings =
        editor.diagnostics().stream()
            .filter(diagnostic -> diagnostic.finding().code().text().equals("AE2540"))
            .map(diagnostic -> new Explainer(editor).explain(diagnostic))
            .toList();
    var design = Files.readString(root.resolve(DESIGN));
    assertEquals(
        List.of(range(design, "ghost"), range(design, "line = azure", "azure")),
        warnings.stream().map(warning -> warning.primary().orElseThrow().range()).toList(),
        editor::toString);
    var queries = new EditorQueries(editor);
    var colors = labels(queries, design, "color = ");
    assertEquals(3, colors.size());
    assertTrue(colors.containsAll(List.of("azure", "amber", "jade")), colors::toString);
    assertEquals(List.of("wire"), labels(queries, design, "line = "));
    assertEquals(List.of("sheet"), labels(queries, design, "panel = "));
    assertEquals(List.of("pin"), labels(queries, design, "dot = "));
    assertEquals(colors, labels(queries, design, "color = ghost", "ghost"));
    assertEquals(List.of("wire"), labels(queries, design, "line = azure", "azure"));
    assertTrue(
        editor.diagnostics().stream().noneMatch(item -> item.standing() == Finding.Standing.ERROR),
        editor::toString);
  }

  @Test
  void planAdviceIncludesKitWordsAndRespectsATieWithADesignWord() throws Exception {
    var root = installSite();
    var path = root.resolve(DESIGN);
    var design = Files.readString(path).replace("color = ghost", "color = ambr");
    var builder = new BuilderSite(root);
    Files.writeString(path, design);
    var snapshot = StaleRun.inputs(root).snapshot().orElseThrow().digits();
    var plan = builder.plan(snapshot);
    assertEquals("finished", plan.path("event").asString(), plan::toString);
    assertTrue(plan.toString().contains("Write `amber`"), plan::toString);
    Files.writeString(path, design + "\nsample extra { alias = amba }\n");
    var tied = new BuilderSite(root).plan(snapshot);
    assertEquals("finished", tied.path("event").asString(), tied::toString);
    assertFalse(tied.toString().contains("Write `amber`"), tied::toString);
    assertFalse(tied.toString().contains("Write `amba`"), tied::toString);
    assertTrue(tied.toString().contains("`amber`"), tied::toString);
    assertTrue(tied.toString().contains("`amba`"), tied::toString);
  }

  @Test
  void anUnreadableKitSuppressesDependentWarningsButLeavesKnownCompletions() throws Exception {
    var root = installSite();
    Files.writeString(root.resolve(KIT), "kit broken { version = 1 }");
    var editor = planner(root).editor(StaleRun.inputs(root), Map.of());
    assertFalse(editor.blocking().findings().isEmpty(), editor::toString);
    var findings = editor.blocking().findings();
    assertTrue(
        findings.stream().anyMatch(f -> f.code() == Code.MEMBER && f.cause() == Cause.MISSING),
        editor::toString);
    assertTrue(
        findings.stream()
            .anyMatch(f -> f.code() == Code.DATA_FILE && f.cause() == Cause.UNREADABLE_KIT),
        editor::toString);
    assertTrue(
        editor.diagnostics().stream()
            .noneMatch(item -> item.finding().code().text().equals("AE2540")));
    var design = Files.readString(root.resolve(DESIGN));
    var colors = labels(new EditorQueries(editor), design, "color = ");
    assertTrue(colors.containsAll(List.of("jade", "amber", "azure")), colors::toString);
  }

  private static EditorQuery.Range range(String text, String word) {
    return range(text, word, word);
  }

  private static EditorQuery.Range range(String text, String marker, String word) {
    int start = text.indexOf(marker) + marker.length() - word.length();
    return new EditorQuery.Range(DESIGN, start, start + word.length());
  }

  private static List<String> labels(EditorQueries queries, String text, String marker) {
    return labels(queries, text, marker, "");
  }

  private static List<String> labels(
      EditorQueries queries, String text, String marker, String word) {
    return queries.completion(DESIGN, range(text, marker, word).start()).stream()
        .map(EditorQuery.Completion::label)
        .toList();
  }
}
