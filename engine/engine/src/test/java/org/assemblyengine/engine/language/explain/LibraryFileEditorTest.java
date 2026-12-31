package org.assemblyengine.engine.language.explain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.Explanation;
import org.junit.jupiter.api.Test;

/// Exercises what an editor says of a string that names a library's data file.
class LibraryFileEditorTest {
  private static final String LIBRARY = ".ae/libraries/locked";
  private static final String LIBRARY_DESIGN = LIBRARY + "/readers.ae";
  private static final String AUTHOR_STEP =
      "Tell the library's author, or lock another version of the library, or of the component that"
          + " carries it. Do not edit the file here: a change to a locked library's file breaks its"
          + " fingerprint.";

  private static String design(String written) {
    return "road route { file = \"" + written + "\" }";
  }

  /// One compile of a site with a file of its own and a locked library with three, whose design at
  /// the given path names a file with the given string.
  private static EditorResult compile(String path, String written) {
    return compileText(path, design(written));
  }

  /// The same compile with the design at the given path written as `text`.
  private static EditorResult compileText(String path, String text) {
    return compileText(path, text, Set.of());
  }

  /// A kit member accepts only kit files, even when a raw data member could name a closer file.
  private static EditorResult compileText(String path, String text, Set<String> kits) {
    var kind =
        new EditorResult.Kind(
            "example.roads",
            "road",
            Map.of("file", "DATA_FILE"),
            List.of(),
            List.of(),
            Optional.empty(),
            Set.of(),
            Map.of(),
            Map.of(),
            Optional.empty(),
            Map.of(),
            EditorResult.Presentation.EMPTY,
            Map.of(),
            kits);
    var metadata =
        new EditorResult.Metadata(
            List.of(kind),
            Map.of(LIBRARY, List.of("example.roads")),
            List.of(),
            List.of(),
            EditorResult.BlockStates.NONE,
            Map.of("fixture.halls", LIBRARY));
    var inputs =
        List.of(
            data("data/hall.txt"),
            data("data/stone.aeki"),
            data("data/stony.aekit"),
            data(LIBRARY + "/data/beams.txt"),
            data(LIBRARY + "/data/beam-s.txt"),
            data(LIBRARY + "/data/stores/list.txt"),
            data(LIBRARY + "/data/solved/route.grade"));
    return new EditorResult(
        List.of(),
        Map.of("site.ae", source("site test { uses = [\"example.roads\"] }"), path, source(text)),
        List.of(),
        Optional.of(inputs),
        Optional.of(metadata),
        Optional.empty(),
        new EditorResult.Status(
            new EditorResult.Stored.Unselected(), new EditorResult.Stored.Unselected(), List.of()));
  }

  private static EditorResult.Source source(String text) {
    return new EditorResult.Source(text.getBytes(StandardCharsets.UTF_8));
  }

  private static EditorResult.Input data(String path) {
    return new EditorResult.Input("data", path, Optional.of("digest"));
  }

  private static String hover(String path, String written) {
    int offset = design(written).indexOf('"') + 2;
    return new EditorQueries(compile(path, written))
        .hover(path, offset)
        .orElseThrow()
        .doc()
        .summary();
  }

  private static Explanation explain(Cause cause, String written) {
    return explain("a.ae", cause, written);
  }

  private static Explanation explain(String path, Cause cause, String written) {
    var place = new Place.Position(path, 1, design(written).indexOf('"') + 1);
    return new Explainer(compile(path, written))
        .explain(new Finding.Named(Code.DATA_FILE, cause, place, written));
  }

  private static List<String> steps(Explanation explanation) {
    return explanation.steps().stream().map(Explanation.Step::text).toList();
  }

  /// A finding in the library's design that a fix would have resolved is for the library's author.
  private static void assertForTheAuthor(Explanation explanation) {
    assertEquals(List.of(), explanation.fixes());
    assertEquals(Explanation.Category.ENVIRONMENT, explanation.category());
    assertEquals(List.of(AUTHOR_STEP), steps(explanation));
  }

  @Test
  void aDataFileOfALibrarysDesignIsOfferedNoEdit() {
    // A string that names the library's file, and a path that names no library.
    for (String written : List.of("fixture.halls:beans.txt", "hall.tx")) {
      assertForTheAuthor(explain(LIBRARY_DESIGN, Cause.MISSING, written));

      Explanation own = explain(Cause.MISSING, written);
      assertEquals(1, own.fixes().size(), written);
      assertEquals(Explanation.Category.SOURCE, own.category(), written);
      assertEquals(List.of(own.fixes().getFirst().title() + "."), steps(own));
    }
  }

  @Test
  void noOtherEditOfALibrarysDesignIsOfferedEither() {
    String text = "road route { fil = \"beams.txt\" }";

    for (String path : List.of("a.ae", LIBRARY_DESIGN)) {
      var place = new Place.Position(path, 1, text.indexOf("fil") + 1);
      Explanation explanation =
          new Explainer(compileText(path, text))
              .explain(new Finding.Named(Code.MEMBER, Cause.UNKNOWN, place, "fil"));

      if (path.equals(LIBRARY_DESIGN)) {
        assertForTheAuthor(explanation);
      } else {
        assertEquals("file", explanation.fixes().getFirst().edits().getFirst().text());
      }
    }
  }

  @Test
  void hoverNamesTheLibraryAndSaysWhetherItsFileIsThere() {
    String reads = "The file `data/beams.txt` of the library `fixture.halls`, which the lowerer";

    assertEquals(reads + " reads.", hover("a.ae", "fixture.halls:beams.txt"));
    assertEquals(reads + " reads.", hover(LIBRARY_DESIGN, "fixture.halls:beams.txt"));
    assertEquals(
        "The file `data/hall.txt` of the library `fixture.halls`, which does not exist.",
        hover("a.ae", "fixture.halls:hall.txt"));
    assertEquals(
        "The file `data/stores/list.txt` of the library `fixture.halls`, which does not exist.",
        hover("a.ae", "fixture.halls:stores/list.txt"));
    assertEquals(
        "The file `data/beams.txt` of the library `fixture.bridges`, which `world.lock` does not"
            + " lock.",
        hover("a.ae", "fixture.bridges:beams.txt"));
  }

  @Test
  void hoverOfAPathCountsOnlyTheOwnersFile() {
    assertEquals("The file `data/hall.txt`, which the lowerer reads.", hover("a.ae", "hall.txt"));
    assertEquals("The file `data/beams.txt`, which does not exist.", hover("a.ae", "beams.txt"));
    assertEquals(
        "The file `data/beams.txt`, which the lowerer reads.", hover(LIBRARY_DESIGN, "beams.txt"));
    assertEquals(
        "The file `data/hall.txt`, which does not exist.", hover(LIBRARY_DESIGN, "hall.txt"));
  }

  @Test
  void anUnlockedLibraryIsAnsweredByTheLockOrTheId() {
    Explanation explanation = explain(Cause.UNLOCKED_LIBRARY, "fixture.bridges:beams.txt");

    assertEquals(
        "`fixture.bridges:beams.txt` names a file of the library `fixture.bridges`, which"
            + " `world.lock` does not lock.",
        explanation.summary());
    assertEquals(
        "Add `fixture.bridges` under `libraries` in `world.lock`, or correct the id.",
        explanation.steps().getFirst().text());
    assertEquals(List.of(), explanation.fixes());
  }

  @Test
  void aMissingFileSuggestsOneTheSameLibraryShips() {
    Explanation explanation = explain(Cause.MISSING, "fixture.halls:beans.txt");

    assertEquals(
        "`data/beans.txt` of the library `fixture.halls` does not exist. Did you mean"
            + " `beams.txt`, which does?",
        explanation.summary());
    assertEquals(
        Optional.of("beams.txt"),
        explanation.facts().stream()
            .filter(fact -> fact.name().equals("data_files"))
            .map(Explanation.Fact::value)
            .findFirst());
    assertEquals(
        "\"fixture.halls:beams.txt\"", explanation.fixes().getFirst().edits().getFirst().text());
  }

  @Test
  void aMalformedPathCannotDisplaceAValidLibraryFile() {
    var own = explain(Cause.MISSING, "fixture.halls:beam_s.txt");
    assertEquals("\"fixture.halls:beams.txt\"", own.fixes().getFirst().edits().getFirst().text());
    assertFalse(own.facts().toString().contains("beam-s.txt"));
    var library = explain(LIBRARY_DESIGN, Cause.MISSING, "beam_s.txt");
    assertForTheAuthor(library);
    assertFalse(library.facts().toString().contains("beam-s.txt"));
    assertFalse(library.summary().contains("beam-s.txt"));
  }

  @Test
  void onlyKitsAreCandidatesForADeclaredKitMember() {
    String written = "stone.aekit";
    String text = design(written);
    var place = new Place.Position("a.ae", 1, text.indexOf('"') + 1);
    var finding = new Finding.Named(Code.DATA_FILE, Cause.MISSING, place, written);
    var explanation = new Explainer(compileText("a.ae", text, Set.of("file"))).explain(finding);
    assertEquals(
        Optional.of("stony.aekit"),
        explanation.facts().stream()
            .filter(fact -> fact.name().equals("data_files"))
            .map(Explanation.Fact::value)
            .findFirst());
    assertEquals("\"stony.aekit\"", explanation.fixes().getFirst().edits().getFirst().text());
  }

  @Test
  void aSolvedFileOrStoreOfALibraryIsNotOffered() {
    Explanation explanation = explain(Cause.MISSING, "fixture.halls:stores/list.txt");

    assertEquals(
        "`fixture.halls:stores/list.txt` names a solved file or a store of the library, which no"
            + " other file can read.",
        explanation.summary());
    assertEquals(List.of(), explanation.fixes());
  }

  @Test
  void aStringWithAColonIsExplainedAsALibrarysFile() {
    Explanation explanation = explain(Cause.MALFORMED_PATH, "Fixture.halls:beams.txt");

    assertEquals(
        "`Fixture.halls:beams.txt` does not name a library's file. A string with a colon is a"
            + " library's id, one colon and a path under that library's `data/`, such as"
            + " `\"example.tiles:kits/blue.aekit\"`, all in lower case.",
        explanation.summary());
    assertEquals(
        "Write the library's id, one colon and the path under its `data/`.",
        explanation.steps().getFirst().text());
  }

  @Test
  void aKitOfALibraryIsPlacedInItsFile() {
    Explanation explanation = explain(Cause.UNREADABLE_KIT, "fixture.halls:kits/plain.aekit");

    assertEquals(
        "`fixture.halls:kits/plain.aekit` names the kit `"
            + LIBRARY
            + "/data/kits/plain.aekit`, which has findings of its own, so nothing is built from"
            + " the design.",
        explanation.summary());
  }
}
