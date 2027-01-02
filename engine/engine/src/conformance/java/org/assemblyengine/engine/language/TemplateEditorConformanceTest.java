package org.assemblyengine.engine.language;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.editor.EditorQuery;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.language.explain.EditorQueries;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.NestedBlock;
import org.junit.jupiter.api.Test;

/// Exercise the written source even when a partial call prevents binding.
class TemplateEditorConformanceTest {
  private static final String DESIGN = "main/design.ae";
  private static final String LIBRARY = ".ae/libraries/" + "a".repeat(64);
  private static final String COMPONENT = "fixture.glint";

  @Test
  void completesTheUnfinishedCallAtEachFixtureCursor() throws IOException {
    String written = TemplateFixtures.read("completion/written").stripTrailing();
    String header = written.substring(0, written.lastIndexOf("= pin") + 1) + " ";
    assertEquals(List.of("shade", "tone"), labels(written + " "));
    assertEquals(List.of("soft", "sharp"), labels(written + " tone = "));
    assertEquals(List.of("points", "weight", "echo"), labels(header + "pin(at = [4, 2, 5]) { "));
    assertEquals(List.of("pin"), labels(header));
  }

  @Test
  void forwardsConstraintsAndFieldsAndKeepsTheDefinitionScope() throws IOException {
    String definitions =
        """
        template glint base(t) { tone = $t }
        template glint paired(word) = base(t = $word) { weight = 1 }
        """;
    assertEquals(List.of("soft", "sharp"), labels(definitions + "glint amber = paired(word = "));
    assertEquals(
        List.of("box", "shade", "points", "echo"),
        labels(definitions + "glint amber = paired(word = sharp) { "));
    assertEquals(
        List.of("std_blue"),
        labels(
            "glint caller {}",
            "glint std_blue {} template glint std_pin { echo = ",
            LIBRARY + "/design.ae"));
    assertEquals(
        List.of("amber", "caller", "std_blue"),
        labels(
            "glint caller {} template glint pin(e) { echo = $e } glint amber = pin(e = ",
            "glint std_blue {}"));
  }

  @Test
  void completesValuesFromAllUsesAndKeepsTheWrittenTokenRanges() throws IOException {
    String definition = "template glint pin(shade, t) { shade = $shade tone = $t }";
    String call = definition + "\nglint amber = pin(shade = \"mine";
    assertEquals(List.of("minecraft:stone"), labels(call));
    assertEquals(
        List.of("t"), labels(definition + "\nglint amber = pin(shade = \"minecraft:stone\", "));
    var hover = queries(call, "").hover(DESIGN, definition.indexOf("$t")).orElseThrow();
    assertEquals(
        new EditorQuery.Range(DESIGN, definition.indexOf("$t"), definition.indexOf("$t") + 2),
        hover.range());
    assertEquals("Input of template `pin`.", hover.doc().summary());
    var query = queries(definition + "\nglint amber = pin(t = soft)", "");
    assertEquals(
        List.of("main.amber"),
        query.symbols(DESIGN).stream().map(EditorQuery.Symbol::name).toList());
    assertEquals(
        List.of(
            new EditorQuery.Range(DESIGN, definition.indexOf("$t"), definition.indexOf("$t") + 2),
            new EditorQuery.Range(
                DESIGN,
                definition.length() + "\nglint amber = pin(".length(),
                definition.length() + "\nglint amber = pin(t".length())),
        query.references(DESIGN, definition.indexOf("$t"), EditorQuery.Declaration.OMIT));
  }

  @Test
  void navigatesOnlyElementInputsAtTheirWrittenDefaultAndArgument() throws IOException {
    String text =
        """
        glint blue {}
        template glint pin(e = blue, t) { echo = $e tone = $t }
        glint amber = pin(e = blue, t = blue)
        """;
    var query = queries(text, "");
    int literal = text.indexOf("blue", text.indexOf("e ="));
    int supplied = text.indexOf("blue", text.indexOf("glint amber"));
    var target = List.of(new EditorQuery.Range(DESIGN, 0, text.indexOf("}") + 1));
    assertEquals(target, query.definition(DESIGN, literal));
    assertEquals(target, query.definition(DESIGN, supplied));
    assertEquals(List.of(), query.definition(DESIGN, text.lastIndexOf("blue")));
    assertEquals(
        List.of(
            new EditorQuery.Range(DESIGN, literal, literal + 4),
            new EditorQuery.Range(DESIGN, supplied, supplied + 4)),
        query.references(DESIGN, supplied, EditorQuery.Declaration.OMIT));
  }

  @Test
  void recoversNestedCallsAndTreatsEachAsAHeaderOnlyBeforeARowName() throws IOException {
    String definition = "template pulse note(n) { count = $n }\n";
    assertEquals(List.of("note"), labels(definition + "chime dawn { pulse high = "));
    assertEquals(List.of("n"), labels(definition + "chime dawn { pulse high = note("));
    assertEquals(
        List.of("parent", "pitch", "pulse"),
        labels(definition + "chime dawn { pulse high = note(n = 2) { "));
    String row = "template glint pin {} glint amber = pin { each first(";
    assertEquals(List.of(), labels(row));
    var hover = queries(row, "").hover(DESIGN, row.indexOf("first")).orElseThrow();
    assertEquals("each first", hover.doc().title());
    assertEquals(List.of("each"), labels("template ink { "));
    assertEquals(List.of(), labels("template ink { each = 1 "));
  }

  @Test
  void completesOnlyTheUnassignedInputsAndFieldsOfTheCurrentRow() throws IOException {
    String text =
        """
        template glint pin(t, w, e = blue) { tone = $t weight = $w echo = $e }
        glint amber = pin(w = 2) {
          shade = "minecraft:stone"
          each west(t = soft) { box = { at = [0, 0, 0] size = [1, 1, 1] } }
          each east\
        """;
    assertEquals(List.of("e", "t"), labels(text + "("));
    assertEquals(List.of("e"), labels(text + "(t = sharp, "));
    assertEquals(List.of("soft", "sharp"), labels(text + "(t = "));
    assertEquals(List.of("box", "points"), labels(text + "(t = sharp) { "));
    assertEquals(List.of("points"), labels(text + " { box = {} "));
    assertEquals(List.of("minecraft:stone"), labels(text + " { shade = \"mine"));
    assertEquals(List.of(), labels("glint amber { each east("));
  }

  @Test
  void rowArgumentsLinkToTheirDefinitionAndHighlightOnlyWrittenUses() throws IOException {
    String library = "template glint std_pin(t) { tone = $t }";
    String text = "glint amber = std_pin { each west(t = soft) {} each east(t = sharp) {} }";
    var query = queries(text, library);
    String path = LIBRARY + "/design.ae";
    int input = library.indexOf("(t") + 1;
    int west = text.indexOf("t =");
    int east = text.lastIndexOf("t =");
    var definition = new EditorQuery.Range(path, input, input + 1);
    assertEquals(List.of(definition), query.definition(DESIGN, east));
    assertEquals(
        List.of(
            new EditorQuery.Range(path, library.indexOf("$t"), library.indexOf("$t") + 2),
            new EditorQuery.Range(DESIGN, west, west + 1),
            new EditorQuery.Range(DESIGN, east, east + 1)),
        query.references(DESIGN, west, EditorQuery.Declaration.OMIT));
    var hover = query.hover(DESIGN, text.indexOf("east")).orElseThrow();
    assertEquals("each east", hover.doc().title());
    assertEquals(
        "`amber_east` is made from `glint amber` using template `std_pin`.", hover.doc().summary());
  }

  @Test
  void elementNamesAndReferencesUseTheRowTokenInsteadOfTheCommonHeader() throws IOException {
    String text =
        """
        template glint pin(e) { echo = $e }
        glint amber = pin { each west(e = amber_east) {} each east(e = amber_west) {} }
        glint blue { echo = amber_west }
        """;
    var query = queries(text, "");
    assertEquals(
        List.of("main.amber_west", "main.amber_east", "main.blue"),
        query.symbols(DESIGN).stream().map(EditorQuery.Symbol::name).toList());
    int first = text.indexOf("amber_west");
    int last = text.lastIndexOf("amber_west");
    int west = text.indexOf("west");
    var row = new EditorQuery.Range(DESIGN, text.indexOf("each west"), text.indexOf("} each") + 1);
    assertEquals(List.of(row), query.definition(DESIGN, last));
    assertEquals(List.of("amber_east", "amber_west", "blue"), labels(query, DESIGN, first));
    assertEquals(
        List.of(
            new EditorQuery.Range(DESIGN, west, west + 4),
            new EditorQuery.Range(DESIGN, first, first + 10),
            new EditorQuery.Range(DESIGN, last, last + 10)),
        query.references(DESIGN, west, EditorQuery.Declaration.INCLUDE));
  }

  @Test
  void nestedRowsUseTheirOwnPathsAndKeepEachElementsScopeSeparate() throws IOException {
    String text =
        """
        template pulse note(n, p = 1) { count = $n pitch = $p }
        template chime band { pulse high = note(n = 2) { each west {} each east(p = 3) {} } }
        chime dawn = band {
          each first { pulse low { count = 2 parent = dawn_first_high_east } }
          each second { pulse low { count = 3 parent = dawn_second_high_west } }
        }
        """;
    var query = queries(text, "");
    int use = text.indexOf("dawn_second_high_west");
    assertEquals(
        List.of("dawn_second_high_east", "dawn_second_high_west", "dawn_second_low"),
        labels(query, DESIGN, use));
    int west = text.indexOf("west");
    assertEquals(
        List.of(new EditorQuery.Range(DESIGN, west, west + 4)), query.definition(DESIGN, use));
    String call =
        "template pulse note(n, p) { count = $n pitch = $p } "
            + "chime dawn { pulse high = note(n = 2) { each west";
    assertEquals(List.of("p"), labels(call + "("));
    assertEquals(List.of("parent", "pulse"), labels(call + "(p = 1) { "));
  }

  @Test
  void completesTheCommonHeaderAndBodyOfANestedCallWithRows() throws IOException {
    String text =
        """
        template pulse note(n) { count = $n }
        chime dawn { pulse high = note(n = 1) { each west {} } }
        """;
    var query = queries(text, "");
    assertEquals(List.of("n"), labels(query, DESIGN, text.indexOf("n = 1")));
    var fields = List.of("parent", "pitch", "pulse");
    assertEquals(fields, labels(query, DESIGN, text.indexOf("each west") - 1));
    assertEquals(fields, labels(query, DESIGN, text.indexOf("} } }") + 1));
  }

  @Test
  void followsANameForwardedThroughANestedRowArgument() throws IOException {
    assertForwardedName(
        """
        template pulse note(related) { count = 1 parent = $related }
        template chime band(x) { pulse high = note { each west(related = $x) {} } }
        chime dawn = band(x = dawn_low) { pulse low { count = 1 } }
        """);
  }

  @Test
  void followsANameUsedInANestedRowBody() throws IOException {
    assertForwardedName(
        """
        template pulse note { count = 1 }
        template chime band(x) { pulse high = note { each west { parent = $x } } }
        chime dawn = band(x = dawn_low) { pulse low { count = 1 } }
        """);
  }

  private static void assertForwardedName(String text) throws IOException {
    assertInstanceOf(Outcome.Done.class, new TemplateFixtures().bind(text));
    var query = queries(text, "");
    int use = text.indexOf("dawn_low");
    int low = text.indexOf("pulse low") + "pulse ".length();
    assertEquals(List.of("dawn_high_west", "dawn_low"), labels(query, DESIGN, use));
    assertEquals(
        List.of(new EditorQuery.Range(DESIGN, low, low + 3)), query.definition(DESIGN, use));
    assertEquals(
        List.of(new EditorQuery.Range(DESIGN, use, use + 8)),
        query.references(DESIGN, low, EditorQuery.Declaration.OMIT));
  }

  @Test
  void restrictsTemplateTargetsToVisibleKindsAndRecoversAfterAnOpenCall() throws IOException {
    String definition = "template glint pin(t) { tone = $t }\n";
    String library = "template glint std_pin(t) { tone = $t }\n";
    assertEquals(List.of("pin", "std_pin"), labels(definition + "glint amber = ", library));
    assertEquals(
        List.of("std_pin"),
        labels(definition, library + "glint std_blue = ", LIBRARY + "/design.ae"));
    assertEquals(List.of("pin"), labels(definition + "glint amber = pin(t = \nglint other = "));
    assertEquals(
        List.of("soft", "sharp"), labels(definition + "template glint alias(t) = pin(t = "));
    assertEquals(List.of("pin"), labels(definition + "template glint alias = "));
    assertEquals(List.of("t"), labels(definition + "glint amber = pin( # next argument\n "));
    assertEquals(List.of(), labels(definition + "glint amber = pin( # next argument"));
  }

  @Test
  void goesToTheWrittenTemplateAndInputAcrossFiles() throws IOException {
    String definition = "template glint std_pin(t) { tone = $t }";
    String call = "glint amber = std_pin(t = ";
    var queries = queries(call, definition);
    String path = LIBRARY + "/design.ae";
    var input = new EditorQuery.Range(path, definition.indexOf("(t") + 1, definition.indexOf(")"));
    assertEquals(
        List.of(new EditorQuery.Range(path, 0, definition.length())),
        queries.definition(DESIGN, call.indexOf("std_pin")));
    assertEquals(List.of(input), queries.definition(DESIGN, call.indexOf("(t") + 1));
    assertEquals(List.of(input), queries.definition(path, definition.indexOf("$t")));
    assertEquals(
        List.of(new EditorQuery.Range(DESIGN, call.indexOf("std_pin"), call.indexOf("("))),
        queries.references(path, definition.indexOf("std_pin"), EditorQuery.Declaration.OMIT));
    assertEquals(List.of(), queries.symbols(path));
  }

  @Test
  void completesAtBothSidesOfAnExistingOpeningParenthesis() throws IOException {
    String text = "template glint pin(t) { tone = $t } glint amber = pin()";
    var query = queries(text, "");
    assertEquals(List.of("t"), labels(query, DESIGN, text.length() - 1));
    String partial = text.replace("pin()", "pi()");
    assertEquals(List.of("pin"), labels(queries(partial, ""), DESIGN, partial.length() - 2));
  }

  @Test
  void completesNestedHeadersAndAllowsAdditionalChildren() throws IOException {
    String written = TemplateFixtures.read("nested/written");
    String before = written.substring(0, written.indexOf("pulse end"));
    assertEquals(List.of("note"), labels(before + "pulse end = no"));
    assertEquals(List.of("pulse", "taps"), labels(before));
    assertEquals(
        List.of("taps"), labels("template chime band { beats = [] } chime dawn = band { "));
    assertEquals(
        List.of("parent", "pitch", "pulse"), labels("template pulse note(n) { count = $n "));
  }

  @Test
  void recoversAnOrdinaryHeaderAfterAnEmptyValue() throws IOException {
    String text = "glint bad { echo =\nglint blue {}";
    assertEquals(
        List.of("main.blue"),
        queries(text, "").symbols(DESIGN).stream().map(EditorQuery.Symbol::name).toList());
  }

  @Test
  void completesAndNavigatesAnInheritedRowInTheCallingElement() throws IOException {
    String text =
        """
        template pulse note(related) { count = 1 parent = $related }
        template pulse alias(x) = note(related = $x)
        template chime band { pulse high { count = 1 } }
        chime dawn = band { pulse low = alias(x = dawn_high) }
        """;
    assertInstanceOf(Outcome.Done.class, new TemplateFixtures().bind(text));
    var query = queries(text, "");
    int high = text.indexOf("high");
    int use = text.indexOf("dawn_high");
    assertEquals(List.of("dawn_high", "dawn_low"), labels(query, DESIGN, use));
    assertEquals(
        List.of(new EditorQuery.Range(DESIGN, high, high + 4)), query.definition(DESIGN, use));
  }

  @Test
  void resolvesNestedInheritedRowsAtTheirWrittenOriginForEachInstance() throws IOException {
    String library =
        """
        template pulse std_pair { count = 1 pulse echo { count = 2 } }
        template chime std_band { pulse high = std_pair }
        """;
    String text =
        """
        template chime band = std_band
        chime dawn = band { pulse low { count = 1 parent = dawn_high_echo } }
        chime dusk = band { pulse low { count = 1 parent = dusk_high_echo } }
        """;
    assertInstanceOf(Outcome.Done.class, new TemplateFixtures().bind(text, "", library));
    var query = queries(text, library);
    int echo = library.indexOf("echo");
    var origin = new EditorQuery.Range(LIBRARY + "/design.ae", echo, echo + 4);
    for (String name : List.of("dawn", "dusk")) {
      String reference = name + "_high_echo";
      int use = text.indexOf(reference);
      assertEquals(
          List.of(name + "_high", name + "_high_echo", name + "_low"), labels(query, DESIGN, use));
      assertEquals(List.of(origin), query.definition(DESIGN, use));
      assertEquals(
          List.of(origin, new EditorQuery.Range(DESIGN, use, use + reference.length())),
          query.references(DESIGN, use, EditorQuery.Declaration.INCLUDE));
    }
  }

  @Test
  void completesDistinctPathsForRepeatedNestedCallsBeforeTheArgumentIsWritten() throws IOException {
    String text =
        """
        template pulse pair { count = 1 pulse echo { count = 2 } }
        template pulse note(related) { count = 1 parent = $related }
        chime dawn { pulse high = pair pulse low = pair pulse end = note(related = dawn_h\
        """;
    assertEquals(List.of("dawn_high", "dawn_high_echo"), labels(text));
    assertEquals(
        List.of("dawn_end", "dawn_high", "dawn_high_echo", "dawn_low", "dawn_low_echo"),
        labels(text.substring(0, text.indexOf("dawn_h"))));
  }

  @Test
  void stopsFollowingCyclicRowTemplates() throws IOException {
    String text =
        """
        template pulse loop { count = 1 pulse again = loop }
        chime dawn { pulse high = loop pulse low { parent =\s
        """;
    assertEquals(List.of("dawn_high", "dawn_high_again", "dawn_low"), labels(text));
  }

  @Test
  void completesLiteralRowsInheritedThroughAnAliasAndFindsTheirWrittenKeys() throws IOException {
    String library =
        """
        template chime std_band(p) {
          beats = [{ key = high count = 1 }, { key = low parent = $p count = 2 }]
        }
        """;
    String text = "template chime band(p) = std_band(p = $p)\nchime dawn = band(p = high)";
    assertInstanceOf(Outcome.Done.class, new TemplateFixtures().bind(text, "", library));
    int use = text.lastIndexOf("high");
    assertEquals(List.of("high", "low"), labels(text.substring(0, use), library));
    int key = library.indexOf("high");
    assertEquals(
        List.of(new EditorQuery.Range(LIBRARY + "/design.ae", key, key + 4)),
        queries(text, library).definition(DESIGN, use));
  }

  @Test
  void followsEffectiveDefiningInputsAcrossAliases() throws IOException {
    String base =
        """
        template chime band(k = high, p) {
          beats = [{ key = $k count = 1 }, { key = low parent = $p count = 2 }]
        }
        """;
    for (String call :
        List.of(
            "chime dawn = band(p = high)",
            "template chime alias(p) = band(p = $p)\nchime dawn = alias(p = high)",
            "template chime alias(p) = band(k = high, p = $p)\nchime dawn = alias(p = high)",
            "template chime alias(x = high, p) = band(k = $x, p = $p)\n"
                + "chime dawn = alias(p = high)",
            "template chime alias(x, p) = band(k = $x, p = $p)\n"
                + "chime dawn = alias(x = high, p = high)")) {
      String text = base + call;
      assertInstanceOf(Outcome.Done.class, new TemplateFixtures().bind(text));
      int use = text.lastIndexOf("high");
      int key = text.lastIndexOf("high", use - 1);
      var query = queries(text, "");
      assertEquals(List.of("high", "low"), labels(query, DESIGN, use), call);
      assertEquals(
          List.of(new EditorQuery.Range(DESIGN, key, key + 4)),
          query.definition(DESIGN, use),
          call);
    }
  }

  @Test
  void anOpenUseCannotEraseAReferenceCandidate() throws IOException {
    String text =
        """
        template chime band(n = high) {
          pulse high { count = 1 parent = $n }
          taps = [{ key = $n count = 2 }]
        }
        chime dawn = band(n = dawn_high)
        """;
    var query = queries(text, "");
    assertEquals(List.of("high"), labels(query, DESIGN, text.indexOf("high")));
    assertEquals(List.of("dawn_high"), labels(query, DESIGN, text.indexOf("dawn_high")));
  }

  @Test
  void keepsCallerRowsOutOfDefinitionCompletion() throws IOException {
    String text =
        """
        template chime band { pulse high { count = 1 parent = high } }
        chime dawn = band { pulse low { count = 2 } }
        """;
    assertInstanceOf(Outcome.Done.class, new TemplateFixtures().bind(text));
    var query = queries(text, "");
    int use = text.indexOf("high", text.indexOf("parent"));
    assertEquals(List.of("high"), labels(query, DESIGN, use));
    int high = text.indexOf("high");
    assertEquals(
        List.of(new EditorQuery.Range(DESIGN, high, high + 4)), query.definition(DESIGN, use));
  }

  @Test
  void navigatesAForwardedLocalNameInItsCallingElement() throws IOException {
    String text =
        """
        template pulse note(related) { count = 1 parent = $related }
        template pulse alias(x) = note(related = $x)
        chime dawn { pulse high { count = 1 } pulse low = alias(x = dawn_high) }
        """;
    var query = queries(text, "");
    int high = text.indexOf("high");
    int use = text.indexOf("dawn_high");
    assertEquals(
        List.of(new EditorQuery.Range(DESIGN, high, high + 4)), query.definition(DESIGN, use));
    assertEquals(
        List.of(new EditorQuery.Range(DESIGN, use, use + 9)),
        query.references(DESIGN, high, EditorQuery.Declaration.OMIT));
  }

  private static List<String> labels(String text) throws IOException {
    return labels(text, "");
  }

  private static List<String> labels(String text, String library) throws IOException {
    return labels(text, library, DESIGN);
  }

  private static List<String> labels(String text, String library, String path) throws IOException {
    int length = path.equals(DESIGN) ? text.length() : library.length();
    return labels(queries(text, library), path, length);
  }

  private static List<String> labels(EditorQueries query, String path, int offset) {
    return query.completion(path, offset).stream().map(EditorQuery.Completion::label).toList();
  }

  private static EditorQueries queries(String text, String library) throws IOException {
    var sources = new LinkedHashMap<String, EditorResult.Source>();
    sources.put("world.ae", source(TemplateFixtures.read("world")));
    sources.put("main/assembly.ae", source(TemplateFixtures.read("assembly")));
    sources.put(DESIGN, source(text));
    sources.put(LIBRARY + "/design.ae", source(library));
    var members = new LinkedHashMap<String, String>();
    members.put("box", "BOX");
    members.put("shade", "RESOURCE_ID");
    members.put("points", "POSITIONS");
    members.put("weight", "NUMBER");
    members.put("tone", "CHOICE");
    members.put("echo", "ELEMENT");
    var glint =
        new EditorResult.Kind(
            COMPONENT,
            "glint",
            members,
            List.of(),
            List.of(),
            Optional.empty(),
            Set.of("points", "weight", "tone", "echo"),
            Map.of("tone", List.of("soft", "sharp")),
            Map.of());
    var ordinary =
        new EditorResult.Kind(
            COMPONENT,
            "template",
            Map.of("each", "INTEGER"),
            List.of(),
            List.of(),
            Optional.empty(),
            Set.of(),
            Map.of(),
            Map.of());
    var metadata =
        new EditorResult.Metadata(
            List.of(glint, ordinary, chime()),
            Map.of(LIBRARY, List.of(COMPONENT)),
            List.of("minecraft:stone"));
    var status =
        new EditorResult.Status(
            new EditorResult.Stored.Unselected(), new EditorResult.Stored.Unselected(), List.of());
    return new EditorQueries(
        new EditorResult(
            List.of(),
            sources,
            List.of(),
            Optional.empty(),
            Optional.of(metadata),
            Optional.empty(),
            status));
  }

  private static EditorResult.Kind chime() {
    var word = new Name("pulse");
    var pulse =
        new NestedBlock(
            new Name("chime"),
            new Name("beats"),
            word,
            new Name("key"),
            true,
            Map.of(word, new Name("parent")));
    var fields =
        List.of(
            new EditorResult.Field(
                "key",
                "NAME",
                false,
                List.of(),
                Optional.of(new EditorResult.LocalNames("beat", EditorResult.NameUse.DEFINES))),
            new EditorResult.Field(
                "parent",
                "NAME",
                true,
                List.of(),
                Optional.of(new EditorResult.LocalNames("beat", EditorResult.NameUse.REFERS))),
            new EditorResult.Field("count", "INTEGER", List.of()),
            new EditorResult.Field("pitch", "NUMBER", true, List.of()));
    return new EditorResult.Kind(
        COMPONENT,
        "chime",
        Map.of("beats", "RECORDS", "taps", "RECORDS"),
        List.of(),
        List.of(),
        Optional.empty(),
        Set.of("beats", "taps"),
        Map.of(),
        Map.of(
            "beats",
            fields,
            "taps",
            List.of(
                new EditorResult.Field(
                    "key",
                    "NAME",
                    false,
                    List.of(),
                    Optional.of(new EditorResult.LocalNames("tap", EditorResult.NameUse.OPEN))),
                new EditorResult.Field("count", "INTEGER", List.of()))),
        Optional.empty(),
        Map.of(),
        EditorResult.Presentation.EMPTY,
        Map.of(),
        Set.of(),
        Optional.empty(),
        Optional.empty(),
        List.of(pulse));
  }

  private static EditorResult.Source source(String text) {
    return new EditorResult.Source(text.getBytes(UTF_8));
  }
}
