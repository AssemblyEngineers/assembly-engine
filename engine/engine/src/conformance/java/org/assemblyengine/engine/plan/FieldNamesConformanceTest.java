package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.editor.EditorQuery;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.Explanation;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.language.TestSites;
import org.assemblyengine.engine.language.explain.EditorQueries;
import org.assemblyengine.engine.language.explain.Explainer;
import org.assemblyengine.engine.plan.core.Conditions;
import org.assemblyengine.engine.registry.Loaded;
import org.assemblyengine.engine.registry.Lowers;
import org.assemblyengine.engine.registry.Registration;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.NestedBlock;
import org.junit.jupiter.api.Test;

/// Bind and complete against the same declarations, including their projection into the editor.
class FieldNamesConformanceTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "field-names");
  private static final String COMPONENT = "fixture.sounds";
  private static final String SITE =
      "site test { language = 1 dimension = \"minecraft:overworld\" "
          + "bounds = { min = [0, 0, 0] max = [9, 9, 9] } uses = [\"fixture.sounds\"] }";
  private static final String PATH = "a.ae";
  private static final String LIBRARY = ".ae/libraries/" + "c".repeat(64);
  private static final Name TONE = new Name("tone");
  private static final Name PULSE = new Name("pulse");
  private static final Name PART = new Name("part");
  private static final Name BELL = new Name("bell");
  private static final Name CHIME = new Name("chime");
  private static final Member SOURCE = new Member(new Name("source"), Member.Type.ELEMENT);
  private static final List<String> VOICES = List.of("peal", "echo");
  private static final List<String> CHOICES = List.of("low", "lot", "bright", "dark");

  private static Member reference(String field) {
    return Member.optional(new Name(field), Member.Type.ELEMENT);
  }

  private static Member open(String field, Name scope) {
    return Member.optional(Member.openName(new Name(field), scope).warningOnUnmatchedName());
  }

  private static Registration song() {
    var steps =
        Member.records(
            new Name("steps"),
            Member.definesName(new Name("key"), PART),
            Member.optional(Member.refersToName(new Name("parent"), PART)),
            Member.optional(SOURCE.acceptingKinds(BELL, CHIME)),
            Member.optional(Member.choice(new Name("mode"), CHOICES.toArray(String[]::new))),
            open("tune", TONE));
    var nested =
        new NestedBlock(
            new Name("song"),
            steps.name(),
            PULSE,
            new Name("key"),
            true,
            Map.of(PULSE, new Name("parent")));
    var members =
        List.of(
            Member.optional(SOURCE.requiringElement()),
            Member.optional(Member.elements(new Name("voices")).acceptingKinds(BELL, CHIME)),
            Member.optional(steps),
            Member.optional(Member.refersToName(new Name("back"), PART)),
            Member.optional(Member.definesName(new Name("title"), TONE)),
            Member.optional(Member.definesName(new Name("tag"), PART)),
            open("from", TONE),
            open("other", PART),
            reference("voice"),
            reference("tone"),
            reference("score"),
            reference("pitch"),
            reference("extra"),
            Member.optional(Member.elements(new Name("notes"))));
    return new Registration(
        "song",
        COMPONENT,
        members,
        List.of(),
        List.of(),
        new Lowers.Forms(_ -> List.of()),
        new TreeMap<>(),
        new MemberPresentation.Kind(List.of(), List.of()),
        Optional.empty(),
        Optional.empty(),
        List.of(nested));
  }

  private static Registration kind(String name, Member... members) {
    return new Registration(
        name,
        COMPONENT,
        List.of(members),
        List.of(),
        List.of(),
        new Lowers.Forms(_ -> List.of()),
        new TreeMap<>());
  }

  private static Registration phrases() {
    var rows =
        List.of(
            "levels",
            "pieces",
            "melodies",
            "boxes",
            "high_notes",
            "avoid",
            "glass",
            "as",
            "arcs",
            "beats");
    var members =
        rows.stream()
            .map(word ->
                Member.optional(Member.records(new Name(word), Member.number(new Name("value")))))
            .toList();
    var facts = MemberPresentation.builder().singular("interval").build();
    var shown = members.getLast().withPresentation(facts);
    return new Registration(
        "phrase",
        COMPONENT,
        members,
        List.of(),
        List.of(),
        new Lowers.Forms(_ -> List.of()),
        new TreeMap<>(),
        new MemberPresentation.Kind(List.of(shown), List.of()));
  }

  private static Registration sharedDefaults() {
    var first =
        Member.optional(new Member(new Name("first"), Member.Type.ELEMENT).acceptingKinds(CHIME));
    var second =
        Member.optional(new Member(new Name("second"), Member.Type.ELEMENT).acceptingKinds(BELL));
    var facts = MemberPresentation.builder().defaultElement(new Name("peal")).build();
    return new Registration(
        "pair",
        COMPONENT,
        List.of(first, second),
        List.of(),
        List.of(),
        new Lowers.Forms(_ -> List.of()),
        new TreeMap<>(),
        new MemberPresentation.Kind(
            List.of(first.withPresentation(facts), second.withPresentation(facts)), List.of()));
  }

  private static Loaded loaded() {
    var source = Member.optional(SOURCE.acceptingKinds(BELL));
    var facts = MemberPresentation.builder().defaultElement(new Name("peal")).build();
    var fallback =
        new Registration(
            "fallback",
            COMPONENT,
            List.of(source),
            List.of(),
            List.of(),
            new Lowers.Forms(_ -> List.of()),
            new TreeMap<>(),
            new MemberPresentation.Kind(List.of(source.withPresentation(facts)), List.of()));
    return new Loaded(
        List.of(
            song(),
            fallback,
            sharedDefaults(),
            phrases(),
            kind(
                "scale",
                Member.optional(Member.number(new Name("mote"))),
                Member.optional(Member.choice(new Name("mode"), CHOICES.toArray(String[]::new))),
                Member.optional(
                    Member.choice(
                        new Name("shade"),
                        "one",
                        "two",
                        "three",
                        "four",
                        "five",
                        "six",
                        "seven",
                        "eight",
                        "nine",
                        "ten"))),
            kind("bell"),
            kind("chime"),
            kind("voice"),
            kind("song_voice"),
            kind("song_tone"),
            kind("bell_tone"),
            kind("bell_score"),
            kind("note"),
            kind("bell_pitch"),
            kind("chime_pitch")),
        List.of(COMPONENT),
        List.of(),
        Conditions.NONE,
        List.of(),
        List.of(),
        Map.of(),
        Map.of(),
        Map.of(LIBRARY, List.of(COMPONENT)),
        Optional.empty(),
        Map.of());
  }

  private static final Loaded LOADED = loaded();

  private static String fixture(String name) throws IOException {
    return Files.readString(FIXTURES.resolve(name + ".ae"));
  }

  /// The main design text and any additional sources shared by binding and editor queries.
  private record Design(String text, Map<String, byte[]> files) {
    Design(String text) {
      this(text, Map.of());
    }

    Map<String, byte[]> sources() {
      var all = new TreeMap<>(files);
      all.put("site.ae", SITE.getBytes(StandardCharsets.UTF_8));
      all.put(PATH, text.getBytes(StandardCharsets.UTF_8));
      return all;
    }

    Site site() {
      var outcome = TestSites.compile(sources(), LOADED.kinds());
      return (Site) assertInstanceOf(Outcome.Done.class, outcome, outcome::toString).value();
    }

    List<Finding> findings() {
      return TestSites.check(sources(), LOADED.kinds());
    }

    EditorResult editor() {
      var captured = new TreeMap<String, EditorResult.Source>();
      sources().forEach((path, bytes) -> captured.put(path, new EditorResult.Source(bytes)));
      return new EditorResult(
          List.of(),
          captured,
          List.of(),
          Optional.empty(),
          Optional.of(EditorProjection.metadata(LOADED, List.of())),
          Optional.empty(),
          new EditorResult.Status(
              new EditorResult.Stored.Unselected(),
              new EditorResult.Stored.Unselected(),
              List.of()));
    }

    List<EditorQuery.Completion> complete(int offset) {
      return new EditorQueries(editor()).completion(PATH, offset);
    }

    List<String> labels(int offset) {
      return complete(offset).stream().map(EditorQuery.Completion::label).toList();
    }

    List<String> at(String marker) {
      int start = text.indexOf(marker);
      assertTrue(start >= 0, marker);
      return labels(start + marker.length());
    }

    String advice(Finding finding, int start, String word) {
      var explanation = new Explainer(editor()).explain(finding);
      assertEquals(
          new EditorQuery.Range(PATH, start, start + word.length()),
          explanation.primary().orElseThrow().range());
      if (!finding.code().text().equals("AE2003")) {
        assertTrue(explanation.fixes().isEmpty(), explanation::toString);
      }
      return explanation.summary()
          + " "
          + explanation.steps().stream().map(Explanation.Step::text).toList();
    }
  }

  @Test
  void bothKindsSelfRepeatsAndEmptyListsSurviveBinding() throws IOException {
    var design = new Design(fixture("targets"));
    var elements =
        design.site().extensions().stream()
            .filter(element -> element.kind().equals("song"))
            .toList();
    assertEquals(
        new Site.MemberValue.ElementsValue(List.of("peal", "echo", "peal")),
        elements.getFirst().members().get("voices"));
    assertEquals(
        new Site.MemberValue.ElementsValue(List.of()), elements.get(1).members().get("voices"));
    assertEquals(List.of("dawn", "dusk", "peal", "echo"), design.at("source = "));
    assertEquals(VOICES, design.at("voices = ["));
    assertEquals(VOICES, design.at("key = first source = "));
    assertEquals(List.of("peal"), design.at("voices = [p"));
  }

  @Test
  void everyBadOccurrenceHasItsOwnRangeAndTheSameChoicesAsItsField() throws IOException {
    var design = new Design(fixture("mixed"));
    var errors = design.findings();
    assertEquals(
        List.of("AE2530", "AE2530", "AE2530", "AE2530"),
        errors.stream().map(f -> f.code().text()).toList());
    var words = List.of("pealx", "dawn", "pealx", "noon");
    int start = design.text.indexOf("voices");
    for (int i = 0; i < words.size(); i++) {
      var word = words.get(i);
      start = design.text.indexOf(word, start);
      var advice = design.advice(errors.get(i), start, word);
      assertEquals(VOICES, design.labels(start));
      assertTrue(advice.contains("`peal`"), advice);
      if (word.equals("dawn")) {
        for (var kind : List.of("song", "bell", "chime")) assertTrue(advice.contains(kind), advice);
        assertTrue(advice.contains("`echo`"), advice);
      }
      start += word.length();
    }
  }

  @Test
  void aNestedReferencePointsBackToItsWrittenWordAndSuppliedFieldsAreUnavailable()
      throws IOException {
    var design = new Design(fixture("nested"));
    var finding = design.findings().getFirst();
    assertEquals("AE2530", finding.code().text());
    int offset = design.text.indexOf("dawn }");
    design.advice(finding, offset, "dawn");
    assertEquals(List.of("peal"), design.labels(offset));
    assertEquals(List.of("dawn_first", "dawn_first_second"), design.at("back = "));
    var fields = design.at("pulse second { ");
    assertFalse(fields.contains("key"));
    assertFalse(fields.contains("parent"));
    assertFalse(fields.contains("source"));
    assertTrue(fields.contains("tune"));
  }

  @Test
  void laterFilesAndLockedLibrariesCountButAnUnrelatedFileDoesNot() {
    var design =
        new Design(
            "song dawn { voices = [peal, echo] }",
            Map.of(
                "z.ae",
                "bell peal {}".getBytes(StandardCharsets.UTF_8),
                LIBRARY + "/saved.ae",
                "chime echo {}".getBytes(StandardCharsets.UTF_8),
                "data/ignore.ae",
                "bell stray {}".getBytes(StandardCharsets.UTF_8)));
    assertEquals(List.of(), design.findings());
    assertEquals(List.of("echo", "peal"), design.at("voices = ["));
  }

  @Test
  void independentLocalAndElementRefusalsBothPointToTheirWords() {
    var design = new Design("song dawn { source = pealx back = missing }\nbell peal {}");
    var errors = design.findings();
    assertEquals(List.of("AE2530", "AE2520"), errors.stream().map(f -> f.code().text()).toList());
    design.advice(errors.getLast(), design.text.indexOf("missing"), "missing");
    var advice = design.advice(errors.getFirst(), design.text.indexOf("pealx"), "pealx");
    assertTrue(advice.contains("Write `peal`"), advice);
    assertEquals(List.of("dawn", "peal"), design.at("source = "));
    assertEquals(List.of(), design.at("back = "));
  }

  @Test
  void completionContinuesAfterWhitespaceInAnUnfinishedElementList() {
    var design = new Design("bell peal {}\nchime echo {}\nsong dawn { voices = [peal, ");
    assertEquals(VOICES, design.at("voices = [peal, "));
  }

  @Test
  void aDefaultMustHaveTheRightKindAndAnExplicitValueOverridesIt() {
    var wrong = new Design("fallback dawn {}\nchime peal {}\nbell echo {}");
    var finding = wrong.findings().getFirst();
    assertEquals("AE2530", finding.code().text());
    wrong.advice(finding, wrong.text.indexOf("dawn"), "dawn");
    var valid = new Design("fallback dawn { source = echo }\nchime peal {}\nbell echo {}");
    assertEquals(List.of(), valid.findings());
    assertEquals(List.of("echo"), valid.at("source = "));
    assertEquals(List.of(), new Design("fallback dawn {}\nbell peal {}").findings());
    assertEquals(
        List.of("AE2344"),
        new Design("fallback dawn {}").findings().stream().map(f -> f.code().text()).toList());
  }

  @Test
  void sharedDefaultsGiveAdviceForTheFieldThatActuallyRefused() {
    var design = new Design("pair dawn {}\nchime peal {}\nbell echo {}");
    var finding = design.findings().getFirst();
    assertEquals("AE2530", finding.code().text());
    var advice = design.advice(finding, design.text.indexOf("dawn"), "dawn");
    assertTrue(advice.contains("field `second`"), advice);
    assertTrue(advice.contains("Choose one of `echo`"), advice);
    assertFalse(advice.contains("Write `peal`"), advice);
    var override = new Design(design.text.replace("dawn {}", "dawn { second = echo }"));
    assertEquals(List.of(), override.findings());
    assertEquals(List.of("echo"), override.at("second = "));
    var duplicate = new Design(design.text.replace("dawn {}", "dawn {}\nsong dawn {}"));
    assertFalse(duplicate.findings().isEmpty());
    assertTrue(duplicate.findings().stream().noneMatch(f -> f.code().text().equals("AE2530")));
  }

  @Test
  void inferenceReordersOnlyThePreferredKindAndNeverFilters() {
    var design =
        new Design(
            """
            song dawn {
              voice = dawn
              tone = dawn
              score = dawn
              pitch = dawn
              extra = dawn
              notes = [dawn]
            }
            song_voice other {}
            bell_tone high {}
            chime_pitch low {}
            voice last {}
            song_tone major {}
            bell_score silent {}
            bell_pitch minor {}
            note soft {}
            voice first {}
            """);
    assertEquals(List.of(), design.findings());
    var order =
        List.of(
            "dawn", "other", "high", "low", "last", "major", "silent", "minor", "soft", "first");
    assertEquals(order, design.at("extra = "));
    assertEquals(order, design.at("pitch = "));
    assertEquals(
        List.of(
            "last", "first", "dawn", "other", "high", "low", "major", "silent", "minor", "soft"),
        design.at("voice = "));
    assertEquals(
        List.of(
            "major", "dawn", "other", "high", "low", "last", "silent", "minor", "soft", "first"),
        design.at("tone = "));
    assertEquals(
        List.of(
            "silent", "dawn", "other", "high", "low", "last", "major", "minor", "soft", "first"),
        design.at("score = "));
    assertEquals(
        List.of(
            "soft", "dawn", "other", "high", "low", "last", "major", "silent", "minor", "first"),
        design.at("notes = ["));
  }

  @Test
  void localAndOpenScopesUseDifferentSetsAndAnOpenWordCannotBeRenamed() {
    var design =
        new Design(
            """
            song dawn { title = soft tag = gold from = loud back = gold }
            song dusk { title = loud tag = blue from = soft back = gold }
            song noon { title = soft from = loud }
            """);
    var finding = design.findings().getFirst();
    assertEquals("AE2520", finding.code().text());
    int offset = design.text.lastIndexOf("gold");
    design.advice(finding, offset, "gold");
    assertEquals(List.of("blue"), design.labels(offset));
    assertEquals(List.of("soft", "loud"), design.at("from = "));
    var queries = new EditorQueries(design.editor());
    int open = design.text.indexOf("from = loud") + "from = ".length();
    assertEquals(Optional.empty(), queries.prepareRename(PATH, open));
    assertEquals(List.of(), queries.definition(PATH, open));
    assertEquals(List.of(), queries.references(PATH, open, EditorQuery.Declaration.INCLUDE));
  }

  @Test
  void cellsCountButAProtectionDoesNot() {
    var design =
        new Design(
            """
            song dawn { source = floor }
            cells floor { box = { min = [0,0,0] max = [0,0,0] } block = "minecraft:stone" }
            protection guard { box = { min = [0,0,0] max = [0,0,0] } allows = [floor] }
            """);
    assertEquals(List.of(), design.findings());
    assertEquals(List.of("dawn", "floor"), design.at("source = "));
  }

  @Test
  void aQuotedItemDoesNotHideOtherBadReferencesInTheList() {
    var design = new Design("song dawn { voices = [\"oops\", pealx, dawn] }\nbell peal {}");
    var findings = design.findings();
    assertEquals(
        List.of("quoted_word", "unknown_element", "wrong_kind"),
        findings.stream().map(f -> f.cause().text()).toList());
    assertEquals(
        List.of("AE2004", "AE2530", "AE2530"),
        findings.stream().map(f -> f.code().text()).toList());
    var advice = design.advice(findings.get(1), design.text.indexOf("pealx"), "pealx");
    assertTrue(advice.contains("Write `peal`"), advice);
    design.advice(findings.getLast(), design.text.lastIndexOf("dawn"), "dawn");
    assertEquals(List.of("peal"), design.labels(design.text.indexOf("pealx")));
  }

  @Test
  void viewsAndProtectionsCanMakeAnElementNameAmbiguous() {
    for (String kind : List.of("protection", "view")) {
      String look = kind.equals("view") ? "look = top " : "";
      var design =
          new Design(
              "bell peal {}\n"
                  + kind
                  + " peal { "
                  + look
                  + "box = { min = [0,0,0] max = [1,1,1] } }\n"
                  + "song dawn { voices = [pealx] }");
      var findings = design.findings();
      assertTrue(findings.stream().anyMatch(f -> f.cause().text().equals("duplicate_name")));
      var missing =
          findings.stream().filter(f -> f.code().text().equals("AE2530")).findFirst().orElseThrow();
      var advice = design.advice(missing, design.text.indexOf("pealx"), "pealx");
      assertFalse(advice.contains("`peal`"), advice);
      assertEquals(List.of(), design.at("voices = ["));
    }
  }

  @Test
  void anUnresolvedDeclarationWithTheSameNameCannotSupplyACorrection() {
    for (String blocks :
        List.of("unknown peal {}\nbell peal {}", "bell peal {}\nunknown peal {}")) {
      var design = new Design("song dawn { voices = [pealx] }\n" + blocks);
      var missing =
          design.findings().stream()
              .filter(f -> f.code().text().equals("AE2530"))
              .findFirst()
              .orElseThrow();
      var advice = design.advice(missing, design.text.indexOf("pealx"), "pealx");
      assertFalse(advice.contains("`peal`"), advice);
      assertEquals(List.of(), design.at("voices = ["));
    }
  }

  @Test
  void syntaxAndAmbiguityTakePrecedenceOverAGuessedTarget() {
    for (var design :
        List.of(
            new Design("song dawn { source = \"oops\" }"),
            new Design("song dawn { source = peal }\nbell peal {}\nchime peal {}"),
            new Design("song dawn { source = peal }\nunknown peal {}"))) {
      var findings = design.findings();
      assertFalse(findings.isEmpty());
      assertTrue(
          findings.stream().noneMatch(f -> f.code().text().equals("AE2530")), findings::toString);
    }
  }

  @Test
  void spellingRequiresOneClosestCandidateAndNeverCreatesAnEdit() {
    for (var miss : List.of("pealx", "peat", "unrelated")) {
      var design = new Design("song dawn { voices = [" + miss + "] }\nbell peal {}\nchime peak {}");
      var error = design.findings().getFirst();
      var advice = design.advice(error, design.text.indexOf(miss), miss).toLowerCase(Locale.ROOT);
      assertEquals(List.of("peal", "peak"), design.at("voices = ["));
      assertEquals(miss.equals("pealx"), advice.contains("write `peal`"), advice);
      assertFalse(advice.contains("write `peak`"), advice);
    }
    for (var miss : List.of("brght", "lox", "unrelated")) {
      var design = new Design("scale test { mode = " + miss + " }");
      var error = design.findings().getFirst();
      var advice = design.advice(error, design.text.indexOf(miss), miss).toLowerCase(Locale.ROOT);
      assertEquals(CHOICES, design.at("mode = "));
      assertEquals(miss.equals("brght"), advice.contains("write `bright`"), advice);
      assertFalse(advice.contains("write `low`"), advice);
      assertFalse(advice.contains("write `lot`"), advice);
      for (var word : CHOICES) assertTrue(advice.contains("`" + word + "`"), advice);
    }
  }

  @Test
  void localSpellingOnlyConsidersDefinitionsOfTheRightScope() {
    var design = new Design("song dawn { tag = peal title = pealx back = pealx }");
    var error = design.findings().getFirst();
    assertEquals("AE2520", error.code().text());
    var advice = design.advice(error, design.text.lastIndexOf("pealx"), "pealx");
    assertEquals(List.of("peal"), design.at("back = "));
    assertTrue(advice.toLowerCase(Locale.ROOT).contains("write `peal`"), advice);
  }

  @Test
  void ambiguousLocalDefinitionsCannotSupplyASpellingCorrection() {
    var design = new Design("song dawn { tag = peal steps = [{ key = peal }] back = pealx }");
    var error =
        design.findings().stream()
            .filter(f -> f instanceof Finding.Named named && named.name().equals("pealx"))
            .findFirst()
            .orElseThrow();
    var advice = design.advice(error, design.text.indexOf("pealx"), "pealx");
    assertFalse(advice.contains("Write `peal`"), advice);
    assertEquals(List.of(), design.at("back = "));
  }

  @Test
  void unknownFieldsOfferOnlyUnassignedNamesAndKeepChoiceAdvice() {
    var top = new Design("scale test { mod = bright }");
    var advice = top.advice(top.findings().getFirst(), top.text.indexOf("mod"), "mod");
    assertTrue(advice.contains("Write `mode`."), advice);
    var row = new Design("song dawn { steps = [{ key = root mod = brght }] }");
    advice = row.advice(row.findings().getFirst(), row.text.indexOf("mod"), "mod");
    assertTrue(advice.contains("Write `mode` and choose"), advice);
    assertTrue(advice.contains("`bright`"), advice);
    var distant = new Design(row.text.replace("mod", "unrelated"));
    advice =
        distant.advice(
            distant.findings().getFirst(), distant.text.indexOf("unrelated"), "unrelated");
    assertFalse(advice.contains("`key`"), advice);
    var full = new Design("scale test { mode = low mote = 1 shade = one mod = dark }");
    advice = full.advice(full.findings().getFirst(), full.text.lastIndexOf("mod"), "mod");
    assertTrue(advice.contains("all its members are supplied"), advice);
    var box =
        new Design(
            "cells floor { box = { min = [0,0,0] mi = [0,0,0] max = [0,0,0] } block ="
                + " \"minecraft:stone\" }");
    advice = box.advice(box.findings().getFirst(), box.text.indexOf("mi ="), "mi");
    assertFalse(advice.contains("Did you mean `min`"), advice);
  }

  @Test
  void anUnknownFieldAndItsValueCanBothNeedCorrections() {
    var design = new Design("scale test { mod = brght }");
    var advice = design.advice(design.findings().getFirst(), design.text.indexOf("mod"), "mod");
    assertTrue(design.at("scale test { ").contains("mode"));
    assertTrue(advice.contains("Did you mean `mode`"), advice);
    assertTrue(advice.contains("`bright`"), advice);
  }

  @Test
  void tiedFieldSpellingsCannotChooseBetweenTwoAvailableFields() {
    var design = new Design("scale test { mope = dark }");
    var advice = design.advice(design.findings().getFirst(), design.text.indexOf("mope"), "mope");
    assertTrue(design.at("scale test { ").containsAll(List.of("mode", "mote")));
    assertFalse(advice.contains("Did you mean"), advice);
  }

  @Test
  void manyTargetsKeepTheirFullCompletionListAndOnlyShowCloseWordsInAdvice() {
    var names = List.of("peal", "peak", "peat", "pear", "pearl", "echo", "dawn", "dusk", "light");
    var design =
        new Design(
            "song noon { voices = [pealx] }\n"
                + names.stream()
                    .map(name -> "bell " + name + " {}\n")
                    .collect(java.util.stream.Collectors.joining()));
    var advice = design.advice(design.findings().getFirst(), design.text.indexOf("pealx"), "pealx");
    assertEquals(names, design.at("voices = ["));
    assertTrue(advice.contains("`peal`"), advice);
    assertFalse(advice.contains("`light`"), advice);
    assertTrue(
        names.stream().filter(name -> advice.contains("`" + name + "`")).count() <= 3, advice);
  }

  @Test
  void aLongChoiceKeepsAllItsCompletionsButLimitsTheAdvice() {
    var design = new Design("scale test { shade = sevn }");
    var advice = design.advice(design.findings().getFirst(), design.text.indexOf("sevn"), "sevn");
    assertEquals(
        List.of("one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten"),
        design.at("shade = "));
    assertTrue(advice.contains("`seven`"), advice);
    assertFalse(advice.contains("`one`"), advice);
    assertFalse(advice.contains("`ten`"), advice);
    var details = new Explainer(design.editor()).explain(design.findings().getFirst()).details();
    assertTrue(
        details.stream()
            .anyMatch(
                detail -> detail.contains("`one`, `two`") && detail.contains("`nine`, `ten`")),
        details::toString);
  }

  @Test
  void aFieldSpellingCannotSuggestAnAssignedFieldOrAFieldSuppliedByNesting() {
    for (var miss : List.of("sourc", "unrelated")) {
      var design = new Design("song dawn { source = dawn " + miss + " = dawn }");
      var advice = design.advice(design.findings().getFirst(), design.text.lastIndexOf(miss), miss);
      assertFalse(design.at("source = dawn ").contains("source"));
      assertFalse(advice.contains("Did you mean `source`"), advice);
    }
    var nested = new Design("song dawn { pulse first { ke = echo } }");
    var advice = nested.advice(nested.findings().getFirst(), nested.text.indexOf("ke ="), "ke");
    assertFalse(nested.at("pulse first { ").contains("key"));
    assertFalse(advice.contains("Did you mean `key`"), advice);
  }

  @Test
  void theSameRowWordAppearsInTheMessageAndCompletion() {
    var rows =
        Map.of(
            "levels", "a level",
            "pieces", "a piece",
            "melodies", "a melody",
            "boxes", "a box",
            "high_notes", "a high note",
            "avoid", "a row of `avoid`",
            "glass", "a row of `glass`",
            "as", "a row of `as`",
            "arcs", "an arc",
            "beats", "an interval");
    rows.forEach((field, phrase) -> {
      var design = new Design("phrase dawn { " + field + " = [{ value = bad }] }");
      var advice = design.advice(design.findings().getFirst(), design.text.indexOf("bad"), "bad");
      assertTrue(advice.toLowerCase(Locale.ROOT).contains(phrase), advice);
      var empty = new Design("phrase dawn { " + field);
      var offered =
          empty.complete(empty.text.length()).stream()
              .filter(item -> item.label().equals(field))
              .findFirst()
              .orElseThrow();
      var info = assertInstanceOf(EditorQuery.FieldInfo.class, offered.info().orElseThrow());
      var guidance = info.guidance().orElseThrow();
      assertTrue(guidance.toLowerCase(Locale.ROOT).contains(phrase), guidance);
    });
  }
}
