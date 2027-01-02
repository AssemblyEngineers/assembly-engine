package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorQuery;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.language.SiteCheck;
import org.assemblyengine.engine.language.TestSites;
import org.assemblyengine.engine.language.explain.EditorQueries;
import org.assemblyengine.engine.language.explain.Explainer;
import org.assemblyengine.engine.layout.WorldFormat;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.plan.core.Conditions;
import org.assemblyengine.engine.registry.Loaded;
import org.assemblyengine.engine.registry.Lowers;
import org.assemblyengine.engine.registry.Registration;
import org.assemblyengine.extension.api.Aspect;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.ValueDeclarations;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;

/// The reader's alternatives overlap. All targets have the same writable members.
class FieldAspectsConformanceTest {
  private static final String MUSIC = "sample.music";
  private static final String ECHO = "sample.echo";
  private static final String LIBRARY = ".ae/libraries/" + "c".repeat(64);
  private static final String PATH = "a.ae";
  private static final Aspect.Id TUNABLE = new Aspect.Id(MUSIC, new Name("tunable"));
  private static final Aspect.Id PITCHED = new Aspect.Id(MUSIC, new Name("pitched"));
  private static final Aspect.Id QUIET = new Aspect.Id(MUSIC, new Name("quiet"));
  private static final Aspect.Id OTHER = new Aspect.Id(ECHO, new Name("tunable"));
  private static final List<String> FITTING = List.of("peal", "peak");
  private static final Member SOURCE = Member.optional(new Name("source"), Member.Type.ELEMENT);
  private static final Loaded LOADED = loaded(List.of(ECHO));

  private static Registration target(String component, String name, Aspect.Id... ids) {
    return new Registration(
        name,
        component,
        List.of(Member.optional(new Name("pitch"), Member.Type.INTEGER)),
        List.of(),
        List.of(),
        new Lowers.Forms(_ -> List.of()),
        new TreeMap<>(),
        new MemberPresentation.Kind(List.of(), List.of()),
        Optional.empty(),
        Optional.empty(),
        List.of(),
        List.of(ids),
        ValueDeclarations.none());
  }

  private static Loaded loaded(List<String> libraryUses) {
    var source = SOURCE.needing(TUNABLE, PITCHED);
    var notes = Member.records(new Name("notes"), SOURCE.needing(PITCHED, QUIET, TUNABLE));
    var members =
        List.of(
            source,
            Member.optional(Member.elements(new Name("voices")).needing(TUNABLE, PITCHED)),
            Member.optional(notes),
            Member.optional(new Name("lone"), Member.Type.ELEMENT).needing(TUNABLE),
            Member.optional(new Name("silent"), Member.Type.ELEMENT).needing(QUIET),
            Member.optional(new Name("plain"), Member.Type.ELEMENT));
    var song =
        new Registration(
            "song",
            MUSIC,
            members,
            List.of(),
            List.of(),
            new Lowers.Forms(_ -> List.of()),
            new TreeMap<>());
    var facts = MemberPresentation.builder().defaultElement(new Name("stone")).build();
    var fallback =
        new Registration(
            "fallback",
            MUSIC,
            List.of(source),
            List.of(),
            List.of(),
            new Lowers.Forms(_ -> List.of()),
            new TreeMap<>(),
            new MemberPresentation.Kind(List.of(source.withPresentation(facts)), List.of()));
    var registrations =
        List.of(
            song,
            fallback,
            target(MUSIC, "bell", TUNABLE, PITCHED),
            target(MUSIC, "chime", PITCHED),
            target(MUSIC, "muted"),
            target(MUSIC, "echo", OTHER),
            target(ECHO, "bell", OTHER));
    var bell = new EditorResult.Claim(MUSIC, "bell");
    var aspects =
        new EditorResult.Aspects(
            Map.of(
                "sample.music:tunable", List.of(bell),
                "sample.music:pitched", List.of(bell, new EditorResult.Claim(MUSIC, "chime")),
                "sample.music:quiet", List.of(),
                "sample.echo:tunable",
                    List.of(
                        new EditorResult.Claim(ECHO, "bell"),
                        new EditorResult.Claim(MUSIC, "echo"))),
            Map.of(MUSIC, List.of(ECHO), ECHO, List.of()));
    return new Loaded(
        registrations,
        List.of(MUSIC, ECHO),
        List.of(),
        Conditions.NONE,
        List.of(),
        List.of(),
        Map.of(),
        Map.of(),
        Map.of(LIBRARY, libraryUses),
        Optional.empty(),
        Map.of(),
        Optional.empty(),
        Map.of(),
        Map.of(),
        aspects.requires(),
        Optional.of(aspects));
  }

  private static String fixture(String name) throws IOException {
    return Files.readString(
        Path.of(System.getProperty("assembly.fixtureRoot"), "field-aspects", name + ".ae"));
  }

  /// Feed the same design and library files to binding and editor recovery.
  private record Design(String text, Map<String, byte[]> sources) {
    Design(String text) {
      this(text, Map.of());
    }

    Map<String, byte[]> files() {
      String site =
          "site test { language = 1 dimension = \"minecraft:overworld\" "
              + "bounds = { min = [0, 0, 0] max = [9, 9, 9] } uses = [\"sample.music\"] }";
      var all = new TreeMap<>(sources);
      all.put("site.ae", site.getBytes(StandardCharsets.UTF_8));
      all.put(PATH, text.getBytes(StandardCharsets.UTF_8));
      return all;
    }

    List<Finding> findings() {
      return TestSites.check(files(), LOADED.kinds());
    }

    EditorResult editor() {
      return editor(files());
    }

    EditorResult editor(Map<String, byte[]> files) {
      return editor(files, LOADED);
    }

    EditorResult editor(Map<String, byte[]> files, Loaded loaded) {
      var captured = new TreeMap<String, EditorResult.Source>();
      files.forEach((path, bytes) -> captured.put(path, new EditorResult.Source(bytes)));
      return new EditorResult(
          List.of(),
          captured,
          List.of(),
          Optional.empty(),
          Optional.of(EditorProjection.metadata(loaded, List.of())),
          Optional.empty(),
          new EditorResult.Status(
              new EditorResult.Stored.Unselected(),
              new EditorResult.Stored.Unselected(),
              List.of()));
    }

    List<String> complete(int start) {
      return new EditorQueries(editor())
          .completion(PATH, start).stream().map(EditorQuery.Completion::label).toList();
    }

    String advice(Finding finding, int start, String word, List<String> choices) {
      assertEquals("AE2530", finding.code().text());
      var explanation = new Explainer(editor()).explain(finding);
      assertEquals(
          new EditorQuery.Range(PATH, start, start + word.length()),
          explanation.primary().orElseThrow().range());
      assertTrue(explanation.fixes().isEmpty());
      assertEquals(choices, complete(start));
      return explanation.summary() + " " + explanation.steps();
    }
  }

  @Test
  void eachBadWordHasItsOwnRangeAndOnlyCheckedClaimantsFit() throws IOException {
    var design = new Design(fixture("mixed"));
    var errors = design.findings();
    var words =
        List.of("other", "stone", "other", "peat", "pealx", "stone", "stone", "peak", "peal");
    assertEquals(words.size(), errors.size(), errors::toString);
    var messages = new ArrayList<String>();
    int start = 0;
    for (int i = 0; i < words.size(); i++) {
      var word = words.get(i);
      start = design.text.indexOf(word, start);
      var choices = i < 7 ? FITTING : i == 7 ? List.of("peal") : List.<String>of();
      var message = design.advice(errors.get(i), start, word, choices);
      messages.add(message);
      if (i < 7) {
        assertTrue(message.contains("`peal`, `peak`"), message);
        assertFalse(message.contains("`dawn`"), message);
      }
      start += word.length();
    }
    assertTrue(
        messages
            .getFirst()
            .contains(
                "`source` needs `sample.music:tunable` or `sample.music:pitched`. `other` has"
                    + " neither."));
    assertTrue(messages.get(3).contains("`peat` is missing."));
    assertFalse(messages.get(3).contains("Write `"));
    assertTrue(messages.get(4).contains("Write `peal`"));
    assertTrue(
        messages
            .get(6)
            .contains(
                "`sample.music:pitched` or `sample.music:quiet` or `sample.music:tunable`. `stone`"
                    + " has none of them."));
    assertTrue(messages.get(7).contains("`peak` lacks it."));
    assertTrue(messages.getLast().contains("No elements fit"));
  }

  @Test
  void eitherAlternativeWorksAndOmissionAndUnrestrictedFieldsStayLegal() throws IOException {
    var design = new Design(fixture("valid"));
    assertEquals(List.of(), design.findings());
    assertEquals(
        FITTING, design.complete(design.text.indexOf("voices = [") + "voices = [".length()));
    assertEquals(
        List.of("peal"),
        design.complete(design.text.indexOf("source = peal") + "source = peal".length()));
    assertEquals(
        List.of("dawn", "dusk", "peal", "peak", "stone", "other"),
        design.complete(design.text.indexOf("absent")));
  }

  /// Only the world format accepts template syntax.
  private static List<Finding> worldFindings(Design design) {
    return worldFindings(design, LOADED);
  }

  private static List<Finding> worldFindings(Design design, Loaded loaded) {
    var world =
        new WorldView(
            Path.of("."),
            "hall",
            List.of(MUSIC),
            "main",
            "minecraft:overworld",
            new Box(new Position(0, 0, 0), new Position(9, 9, 9)),
            new WorldFormat(Optional.empty(), Map.of())) {};
    return SiteCheck.inspect(world, worldFiles(design), loaded.kinds(), path -> false, List.of())
        .findings();
  }

  private static Map<String, byte[]> worldFiles(Design design) {
    var files = new TreeMap<>(design.sources());
    files.put("main/a.ae", design.text().getBytes(StandardCharsets.UTF_8));
    files.put(
        "world.ae",
        "world hall { format = 2 language = 1 uses = [\"sample.music\"] }"
            .getBytes(StandardCharsets.UTF_8));
    files.put(
        "main/assembly.ae",
        ("assembly main { dimension = \"minecraft:overworld\" "
                + "bounds = { min = [0, 0, 0] max = [9, 9, 9] } }")
            .getBytes(StandardCharsets.UTF_8));
    return files;
  }

  @Test
  void templateInputsKeepTheQualifiedRuleAndTheSupplyingFile() {
    var design =
        new Design(
            "song dawn = theme(note = other)\nbell peal {}",
            Map.of(
                "main/b.ae",
                "template song theme(note) { source = $note }".getBytes(StandardCharsets.UTF_8),
                LIBRARY + "/saved.ae",
                "bell other {}".getBytes(StandardCharsets.UTF_8)));
    var error = worldFindings(design).getFirst();
    assertEquals("AE2530", error.code().text());
    assertEquals("main/a.ae", ((Place.Position) error.place()).path());
    var editor = design.editor(worldFiles(design));
    var explanation = new Explainer(editor).explain(error);
    int start = design.text.indexOf("other");
    assertEquals(
        new EditorQuery.Range("main/a.ae", start, start + "other".length()),
        explanation.primary().orElseThrow().range());
    assertTrue(explanation.summary().contains("`other` has neither."), explanation.summary());
    assertEquals(
        List.of("peal"),
        new EditorQueries(editor)
            .completion("main/a.ae", start).stream().map(EditorQuery.Completion::label).toList());
  }

  @Test
  void everyForwardedUseIsCheckedOnceAtTheSupplyingWord() {
    var design =
        new Design(
            """
            template song base(note) { plain = $note voices = [$note] }
            template song theme(word = other) = base(note = $word)
            song dawn = theme
            song dusk = theme
            muted other {}
            """);
    var findings = worldFindings(design);
    assertEquals(List.of("AE2530"), findings.stream().map(f -> f.code().text()).toList());
    var editor = design.editor(worldFiles(design));
    var explanation = new Explainer(editor).explain(findings.getFirst());
    int start = design.text.indexOf("other");
    assertEquals(
        new EditorQuery.Range("main/a.ae", start, start + "other".length()),
        explanation.primary().orElseThrow().range());
    assertTrue(explanation.summary().contains("`voices` needs"), explanation.summary());
  }

  @Test
  void adviceAndCompletionIntersectEveryUseOfTheInput() {
    var design =
        new Design(
            """
            template song theme(note = other) { source = $note lone = $note }
            muted other {}
            chime peak {}
            bell peal {}
            """);
    checkInput(design, LOADED, "main/a.ae", design.text);
  }

  @Test
  void aLibraryInputCanOnlySuggestItsOwnElements() {
    var library =
        """
        template song theme(note = other) { source = $note }
        muted other {}
        bell peal {}
        """;
    String path = LIBRARY + "/saved.ae";
    var design =
        new Design("chime peak {}", Map.of(path, library.getBytes(StandardCharsets.UTF_8)));
    checkInput(design, loaded(List.of(MUSIC)), path, library);
  }

  private static void checkInput(Design design, Loaded loaded, String path, String text) {
    var findings = worldFindings(design, loaded);
    assertEquals(List.of("AE2530"), findings.stream().map(f -> f.code().text()).toList());
    var editor = design.editor(worldFiles(design), loaded);
    int start = text.indexOf("other");
    var explanation = new Explainer(editor).explain(findings.getFirst());
    assertEquals(
        new EditorQuery.Range(path, start, start + "other".length()),
        explanation.primary().orElseThrow().range());
    assertTrue(explanation.summary().contains("`source` needs"), explanation.summary());
    var steps = explanation.steps().toString();
    if (!path.startsWith(LIBRARY)) assertTrue(steps.contains("`peal`"), steps);
    assertFalse(steps.contains("`peak`"), steps);
    assertEquals(
        List.of("peal"),
        new EditorQueries(editor)
            .completion(path, start).stream().map(EditorQuery.Completion::label).toList());
  }

  @Test
  void aTemplateChecksAnUnusedDefaultAgainstItsFields() {
    var design = new Design("template song theme(note = other) { source = $note }\nmuted other {}");
    assertEquals(
        List.of("AE2530"), worldFindings(design).stream().map(f -> f.code().text()).toList());
  }

  @Test
  void aLibraryKindWithTheSameWordHasItsOwnClaims() {
    var design =
        new Design(
            "song dawn { source = other }\nbell peal {}",
            Map.of(LIBRARY + "/saved.ae", "bell other {}".getBytes(StandardCharsets.UTF_8)));
    var error = design.findings().getFirst();
    var message = design.advice(error, design.text.indexOf("other"), "other", List.of("peal"));
    assertTrue(message.contains("`other` has neither."), message);
  }

  @Test
  void aLongListLimitsAdviceButKeepsEveryClaimantInCompletionOrder() {
    var names = List.of("peal", "peak", "peat", "pear", "pearl", "echo", "dawn", "dusk", "light");
    var text = new StringBuilder("song noon { source = pealx }\n");
    for (var name : names) text.append("bell ").append(name).append(" {}\n");
    text.append("muted pealz {}");
    var design = new Design(text.toString());
    var error = design.findings().getFirst();
    var advice = design.advice(error, design.text.indexOf("pealx"), "pealx", names);
    assertTrue(advice.contains("Write `peal`"), advice);
    assertTrue(advice.contains("Use completion to see all 9 values"), advice);
    assertFalse(advice.contains("`pealz`"), advice);
    assertFalse(advice.contains("`light`"), advice);
    assertTrue(names.stream().filter(name -> advice.contains("`" + name + "`")).count() <= 3);
  }

  @Test
  void anUnknownKindWithTheSameNameExcludesTheClaimantInEitherOrder() {
    for (var declarations :
        List.of("unknown peal {}\nbell peal {}", "bell peal {}\nunknown peal {}")) {
      var design = new Design("song dawn { source = pealx }\n" + declarations);
      var error =
          design.findings().stream()
              .filter(finding -> finding.code().text().equals("AE2530"))
              .findFirst()
              .orElseThrow();
      var advice = design.advice(error, design.text.indexOf("pealx"), "pealx", List.of());
      assertFalse(advice.contains("`peal`"), advice);
    }
  }

  @Test
  void anUnresolvedOrAmbiguousTargetKeepsItsOwnFinding() {
    for (var declarations : List.of("unknown peal {}", "bell peal {}\nmuted peal {}")) {
      var design = new Design("song dawn { source = peal }\n" + declarations);
      var errors = design.findings();
      assertFalse(errors.isEmpty());
      assertTrue(errors.stream().noneMatch(f -> f.code().text().equals("AE2530")));
      assertEquals(List.of(), design.complete(design.text.indexOf("peal")));
    }
  }

  @Test
  void aDefaultUsesTheSameLookupAtTheEnclosingElement() {
    var design = new Design("fallback dawn {}\nmuted stone {}\nbell peal {}");
    var error = design.findings().getFirst();
    assertEquals("AE2530", error.code().text());
    var explanation = new Explainer(design.editor()).explain(error);
    int start = design.text.indexOf("dawn");
    assertEquals(
        new EditorQuery.Range(PATH, start, start + 4), explanation.primary().orElseThrow().range());
    assertTrue(explanation.summary().contains("`stone` has neither."));
    var explicit = new Design("fallback dawn { source = peal }\nmuted stone {}\nbell peal {}");
    assertEquals(List.of(), explicit.findings());
    assertEquals(List.of("peal"), explicit.complete(explicit.text.indexOf("peal")));
  }
}
