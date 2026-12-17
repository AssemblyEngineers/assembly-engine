package org.assemblyengine.engine.language;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.editor.EditorQuery;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.language.explain.EditorQueries;
import org.assemblyengine.engine.plan.SettingsCases;
import org.assemblyengine.engine.plan.SettingsCases.Component;
import org.assemblyengine.engine.plan.SettingsCases.Group;
import org.assemblyengine.engine.plan.SettingsCases.Setting;
import org.assemblyengine.engine.plan.SettingsCases.Usage;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/// Runs the design cases of the settings fixtures through the engine's formatter and editor: the
/// canonical form of each design file, and what completion, hover and the document symbols give for
/// the first design file, from the registration metadata the components of the case give.
class SettingsEditorConformanceTest {
  private static final String DESIGN = "design.ae";
  // The number an editor gives the kind of a block-type or group-name completion item.
  private static final int BLOCK = 7;

  @TestFactory
  Stream<DynamicTest> canonicalFormOfEveryDesignFile() throws IOException {
    List<Path> cases = designCases();
    assertFalse(cases.isEmpty(), "the settings fixtures hold no design case");

    return cases.stream()
        .map(directory -> dynamicTest(name(directory), () -> canonicalForm(directory)));
  }

  @TestFactory
  Stream<DynamicTest> theEditorOfEveryCaseThatHasQueries() throws IOException {
    return designCases().stream()
        .filter(directory -> Files.exists(directory.resolve("editor.txt")))
        .map(directory -> dynamicTest(name(directory), () -> editor(directory)));
  }

  private static List<Path> designCases() throws IOException {
    return SettingsCases.all().stream()
        .filter(directory -> Files.exists(directory.resolve(DESIGN)))
        .toList();
  }

  private static String name(Path directory) {
    return directory.getFileName().toString();
  }

  // The canonical form --------------------------------------------------------------------------

  private static void canonicalForm(Path directory) throws IOException {
    String design = SettingsCases.text(directory, DESIGN);
    boolean differs = Files.exists(directory.resolve("canonical.ae"));
    String expected = differs ? SettingsCases.text(directory, "canonical.ae") : design;

    assertEquals(expected, canonical(DESIGN, design));
    assertEquals(differs, !expected.equals(design), "canonical.ae is present only when needed");

    // Every other file of a case is in canonical form already.
    for (String file : List.of("more.ae", "library.ae")) {
      if (Files.exists(directory.resolve(file))) {
        String text = SettingsCases.text(directory, file);
        assertEquals(text, canonical(file, text), file);
      }
    }
  }

  private static String canonical(String path, String text) {
    Outcome<CanonicalText> formatted =
        Formatter.format(path, text.getBytes(StandardCharsets.UTF_8));
    var done = assertInstanceOf(Outcome.Done.class, formatted, formatted.toString());
    return ((CanonicalText) done.value()).text();
  }

  // The editor ----------------------------------------------------------------------------------

  private static void editor(Path directory) throws IOException {
    List<Component> components = SettingsCases.components(directory);
    String design = SettingsCases.text(directory, DESIGN);
    for (String line : SettingsCases.lines(directory, "editor.txt")) {
      String query = line.substring(0, line.indexOf(" | "));
      String expected = line.substring(line.indexOf(" | ") + 3);
      List<String> words = List.of(query.split(" "));
      String actual =
          switch (words.getFirst()) {
            case "hover" -> hover(components, design, words.get(1));
            case "symbols" -> symbols(components, design);
            case "completion" ->
                switch (words.get(1)) {
                  case "members" -> members(components, design);
                  case "type" -> types(components, words.get(2));
                  case "group" -> groups(components, words.get(2));
                  default -> throw new AssertionError(line);
                };
            default -> throw new AssertionError(line);
          };

      assertEquals(expected, actual, line);
    }
  }

  /// The settings the first block does not hold, as the editor offers them with the cursor on a
  /// blank line before the block's closing brace.
  private static String members(List<Component> components, String design) {
    int close = design.indexOf("\n}") + 1;
    String edited = design.substring(0, close) + "  \n" + design.substring(close);
    var queries = queries(components, Map.of(DESIGN, edited));
    int cursor = edited.indexOf("  \n}") + 2;
    return list(queries.completion(DESIGN, cursor), false);
  }

  /// A setting's type and presence. The name is hovered where the block holds it, and a setting the
  /// block leaves out is written at the end of the block first.
  private static String hover(List<Component> components, String design, String member) {
    int close = design.indexOf("\n}") + 1;
    String edited =
        design.contains(member + " =")
            ? design
            : design.substring(0, close) + "  " + member + " = 0\n" + design.substring(close);
    var queries = queries(components, Map.of(DESIGN, edited));
    var doc = queries.hover(DESIGN, edited.indexOf(member + " =")).orElseThrow().doc();
    String title = doc.title();
    String type = title.substring(title.indexOf(": ") + 2, title.indexOf(" ("));
    String presence = title.contains("(optional)") ? "optional" : "required";
    return "type=" + type + " presence=" + presence;
  }

  /// The block types that begin with the prefix, as the files of a site offer them together: a
  /// design file's, and the `site` block of `site.ae`.
  private static String types(List<Component> components, String prefix) {
    var items = new TreeMap<String, EditorQuery.Completion>(CodePointOrder.INSTANCE);
    var inDesign = queries(components, Map.of(DESIGN, prefix));
    inDesign.completion(DESIGN, prefix.length()).forEach(item -> items.put(item.label(), item));
    var inSite = queries(components, Map.of("site.ae", prefix));
    inSite
        .completion("site.ae", prefix.length())
        .forEach(item -> items.putIfAbsent(item.label(), item));
    return list(List.copyOf(items.values()), true);
  }

  /// The groups that begin with the prefix, offered in the name of a settings block.
  private static String groups(List<Component> components, String prefix) {
    String edited = "settings " + prefix;
    var queries = queries(components, Map.of(DESIGN, edited));
    return list(queries.completion(DESIGN, edited.length()), true);
  }

  private static String symbols(List<Component> components, String design) {
    var queries = queries(components, Map.of(DESIGN, design));
    String names =
        queries.symbols(DESIGN).stream()
            .map(EditorQuery.Symbol::name)
            .collect(Collectors.joining(" "));
    return names.isEmpty() ? "-" : names;
  }

  /// Completion items as `editor.txt` writes them: the settings as `name/TYPE`, in code point
  /// order, and the block types and groups as `label/7/detail`.
  private static String list(List<EditorQuery.Completion> items, boolean withKind) {
    var sorted = new ArrayList<>(items);
    sorted.sort((a, b) -> CodePointOrder.INSTANCE.compare(a.label(), b.label()));
    String text =
        sorted.stream()
            .map(item ->
                item.label() + (withKind ? "/" + number(item.kind()) : "") + "/" + item.detail())
            .collect(Collectors.joining(" "));
    return text.isEmpty() ? "-" : text;
  }

  private static int number(EditorQuery.CompletionKind kind) {
    assertEquals(EditorQuery.CompletionKind.BLOCK, kind);
    return BLOCK;
  }

  /// The queries of an editor over the files of the site, with the files given in place of the
  /// case's own, and the metadata the components of the case give.
  private static EditorQueries queries(List<Component> components, Map<String, String> replaced) {
    String uses =
        components.stream()
            .filter(component -> component.usage() == Usage.SITE)
            .map(component -> "\"" + component.id() + "\"")
            .collect(Collectors.joining(", "));
    String site =
        replaced.getOrDefault(
            "site.ae",
            "site test { language = 1 dimension = \"minecraft:overworld\" "
                + "bounds = { min = [0, 0, 0] max = [10, 10, 10] } uses = ["
                + uses
                + "] }\n");
    var sources = new LinkedHashMap<String, EditorResult.Source>();
    sources.put("site.ae", new EditorResult.Source(site.getBytes(StandardCharsets.UTF_8)));
    sources.put(
        DESIGN,
        new EditorResult.Source(
            replaced.getOrDefault(DESIGN, "").getBytes(StandardCharsets.UTF_8)));

    var kinds = new ArrayList<EditorResult.Kind>();
    var groups = new ArrayList<EditorResult.Group>();
    for (Component component : components) {
      for (SettingsCases.Kind kind : component.kinds()) {
        kinds.add(
            new EditorResult.Kind(
                component.id(),
                kind.name(),
                Map.of(),
                List.of(),
                List.of(),
                Optional.empty(),
                Set.of(),
                Map.of(),
                Map.of()));
      }
      component.groups().stream()
          .findFirst()
          .ifPresent(group -> groups.add(group(component.id(), group)));
    }

    var status =
        new EditorResult.Status(
            new EditorResult.Stored.Unselected(), new EditorResult.Stored.Unselected(), List.of());
    return new EditorQueries(
        new EditorResult(
            List.of(),
            sources,
            List.of(),
            Optional.empty(),
            Optional.of(new EditorResult.Metadata(kinds, Map.of(), List.of(), groups)),
            Optional.empty(),
            status));
  }

  /// A group as the editor's metadata holds it.
  private static EditorResult.Group group(String component, Group group) {
    var members = new LinkedHashMap<String, String>();
    var optional = new LinkedHashSet<String>();
    var choices = new LinkedHashMap<String, List<String>>();
    var fields = new LinkedHashMap<String, List<EditorResult.Field>>();
    for (Setting setting : group.settings()) {
      members.put(setting.name(), setting.type());
      if (setting.optional()) {
        optional.add(setting.name());
      }
      if (setting.type().equals("CHOICE")) {
        choices.put(setting.name(), setting.words());
      }
      if (setting.type().equals("RECORDS")) {
        fields.put(
            setting.name(),
            setting.fields().stream()
                .map(field -> new EditorResult.Field(field.name(), field.type(), field.words()))
                .toList());
      }
    }

    return new EditorResult.Group(component, group.name(), members, optional, choices, fields);
  }
}
