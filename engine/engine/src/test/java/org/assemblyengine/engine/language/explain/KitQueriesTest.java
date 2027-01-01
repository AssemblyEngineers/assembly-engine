package org.assemblyengine.engine.language.explain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorQuery;
import org.assemblyengine.engine.editor.EditorResult;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/// Pins what the editor offers in the open text of a kit, including one the kit reader refuses.
class KitQueriesTest {
  private static final String PATH = "data/kits/wall.aekit";

  /// A kit with two roles, two letters, a brace and two parts.
  private static final String KIT =
      """
      kit wall {
        version = 1
        roles = { deck = "minecraft:stone" rail = "minecraft:lantern[hanging=true]" }
        legend = { d = deck w = web }
      }
      brace web {
        flat = "minecraft:stone"
      }
      part post {
        cells = [ { at = [0, 0, 0] role = rail } ]
      }
      part arm {
        cells = []
        else = post
      }
      """;

  @Test
  void aWrongTypeInAKitMarksTheWholeValue() {
    String kit = "kit a { version = [1] roles = {} legend = {} }";
    var finding =
        new Finding.Named(Code.VALUE, Cause.WRONG_TYPE, new Place.Position(PATH, 1, 19), "version");
    var explanation = new Explainer(result(kit, metadata())).explain(finding);
    assertEquals(new EditorQuery.Range(PATH, 18, 21), explanation.primary().orElseThrow().range());
  }

  @Test
  void offersTheEntryTypesBetweenEntriesWithoutKitWhenTheFileHasOne() {
    assertEquals(List.of("brace", "kit", "part", "section"), labels("|"));
    assertEquals(List.of("brace", "part", "section"), labels(KIT + "|"));
    assertEquals(List.of("section"), labels(KIT + "se|"));
    assertEquals(List.of("kit"), labels("ki|t a { }"));
    assertEquals(List.of(), labels(KIT + "# se|"));
  }

  @Test
  void offersTheKeysThatAreNotWrittenWhereAKeyBelongs() {
    assertEquals(List.of("legend", "roles"), labels("kit a { version = 1 | }"));
    assertEquals(List.of("legend", "roles", "surfaces"), labels("kit a { version = 2 | }"));
    assertEquals(
        List.of("deck"), labels("kit a { roles = { deck = \"demo:solid\" } surfaces = { | } }"));
    assertEquals(List.of("bay"), labels("section a { at = [0, 0] rows = [] b| }"));
    assertEquals(List.of("diagonal", "flat", "gentle", "steep"), labels("brace a {|}"));
    assertEquals(List.of("cells", "else"), labels("part a {\n  |\n"));
    assertEquals(List.of("role"), labels("part a { cells = [ { at = [0, 0, 0] | } ] }"));
    // The keys of `roles` and `legend` are the author's.
    assertEquals(List.of(), labels("kit a { roles = { | } }"));
    assertEquals(List.of(), labels("kit a { legend = { d| } }"));
    assertEquals(List.of(), labels("kit a { version = | }"));
    assertEquals(List.of(), labels("part a { cells = [ | ] }"));
  }

  @Test
  void offersTheNamesOfTheKitWhereEachCanStand() {
    assertEquals(List.of("deck", "rail", "web"), labels(KIT.replace("d = deck", "d = |")));
    assertEquals(List.of("deck", "rail"), labels(KIT.replace("role = rail", "role = |")));
    assertEquals(List.of("rail"), labels(KIT.replace("role = rail", "role = ra|")));
    assertEquals(List.of("post"), labels(KIT.replace("else = post", "else = |")));
    assertEquals(List.of(), labels(KIT.replace("d = deck", "d = \"de|\"")));
    assertEquals(List.of(), labels(KIT.replace("version = 1", "version = 1|")));
  }

  @Test
  void offersTheIdsAndPropertiesOfTheRegistryInABlockString() {
    assertEquals(
        List.of("minecraft:lantern", "minecraft:stone"),
        labels("kit a { roles = { r = \"mine|\" } }"));
    assertEquals(List.of("minecraft:lantern"), labels("brace a { flat = \"minecraft:l|"));
    assertEquals(
        List.of("hanging", "waterlogged"), labels("brace a { flat = \"minecraft:lantern[|]\" }"));
    assertEquals(
        List.of("waterlogged"), labels("brace a { flat = \"minecraft:lantern[hanging=true,|]\" }"));
    assertEquals(
        List.of("waterlogged"),
        labels("brace a { flat = \"minecraft:lantern[w|,hanging=true]\" }"));
    assertEquals(
        List.of("false", "true"), labels("brace a { flat = \"minecraft:lantern[hanging=t|]\" }"));
    assertEquals(List.of(), labels("brace a { flat = \"minecraft:lantern[hanging=true]|\" }"));
    assertEquals(List.of(), labels("brace a { flat = \"minecraft:nothing[|]\" }"));
    assertEquals(List.of(), labels("brace a { flat = \"minecraft:stone\"| }"));
    assertEquals(List.of(), labels("brace a { flat = |\"minecraft:stone\" }"));
  }

  @Test
  void offersNoBlockWithoutARegistry() {
    var cursor = new Marked("kit a { roles = { r = \"|\" } }");

    var result = result(cursor.text(), null);

    assertEquals(List.of(), new EditorQueries(result).completion(PATH, cursor.offset()));
  }

  @Test
  void hoverOverARoleABraceOrALetterSaysWhatItPaints() {
    assertEquals(
        List.of("role rail", "Block `minecraft:lantern[hanging=true]`"),
        hover(KIT.replace("role = rail", "role = ra|il")));
    assertEquals(
        List.of("role deck", "Block `minecraft:stone`", "Letters `d`"),
        hover(KIT.replace("d = deck", "d = de|ck")));
    assertEquals(
        List.of("brace web", "Blocks flat `minecraft:stone`", "Letters `w`"),
        hover(KIT.replace("brace web", "brace we|b")));
    assertEquals(
        List.of("d = deck", "Block `minecraft:stone`"),
        hover(KIT.replace("d = deck", "|d = deck")));
    assertEquals(
        List.of("w = web", "Blocks flat `minecraft:stone`"),
        hover(KIT + "section s { rows = [ \".|wd\" ] }"));
    // A name the kit does not declare is none of its names.
    assertEquals(List.of(), hover(KIT.replace("role = rail", "role = no|ne")));
    assertEquals(List.of(), hover(KIT + "section s { rows = [ \"x|\" ] }"));
    assertEquals(List.of(), hover(KIT.replace("else = post", "else = po|st")));
  }

  @Test
  void hoverOverAnEntryTypeOrAKeySaysWhatItHolds() {
    assertEquals("kit <name> { ... }", hover(KIT.replace("kit wall", "k|it wall")).getFirst());
    assertEquals("flat = block string", hover(KIT.replace("flat =", "fl|at =")).getFirst());
    assertEquals("else = word, optional", hover(KIT.replace("else =", "els|e =")).getFirst());
    // A role's key is the author's, and so is an entry of another type.
    assertEquals(List.of(), hover("thing a { fl|at = 1 }"));
    assertEquals(List.of(), hover("brace a { wi|de = 1 }"));
  }

  @Test
  void definitionLeadsFromAUseToTheFirstDeclarationAndNowhereFromADeclaration() {
    String kit = KIT + "section s { rows = [ \"d.d\" ] }";
    assertEquals(List.of("deck"), definition(kit.replace("d = deck", "d = de|ck")));
    assertEquals(
        List.of("deck"), definition(kit.replace("legend =", "surfaces = { de|ck = [] } legend =")));
    assertEquals(List.of("rail"), definition(kit.replace("role = rail", "role = ra|il")));
    assertEquals(List.of("web"), definition(kit.replace("w = web", "w = we|b")));
    assertEquals(List.of("post"), definition(kit.replace("else = post", "else = po|st")));
    assertEquals(List.of("d"), definition(kit.replace("\"d.d\"", "\"d.|d\"")));
    assertEquals(List.of(), definition(kit.replace("\"d.d\"", "\"d|.d\"")));
    assertEquals(List.of(), definition(kit.replace("brace web", "brace we|b")));
    assertEquals(List.of(), definition(kit.replace("role = rail", "role = no|ne")));
    // A repeated name leads to the first.
    assertEquals(
        List.of(kit.indexOf("post")),
        starts(kit.replace("else = post", "else = po|st") + "\npart post { cells = [] }"));
  }

  @Test
  void referencesAreTheUsesInTheOrderOfTheFile() {
    String kit = KIT + "section s { rows = [ \"d.d\" ] }";
    int row = kit.indexOf("\"d.d\"");
    int key = kit.indexOf("d = deck");
    for (String marked :
        List.of(kit.replace("d = deck", "|d = deck"), kit.replace("\"d.d\"", "\"d.|d\""))) {
      assertEquals(
          List.of(key, row + 1, row + 3), references(marked, EditorQuery.Declaration.INCLUDE));
      assertEquals(List.of(row + 1, row + 3), references(marked, EditorQuery.Declaration.OMIT));
    }
    assertEquals(
        List.of(kit.indexOf("rail ="), kit.indexOf("rail }")),
        references(kit.replace("role = rail", "role = ra|il"), EditorQuery.Declaration.INCLUDE));
    assertEquals(
        List.of(), references(kit.replace("version", "vers|ion"), EditorQuery.Declaration.INCLUDE));
  }

  @Test
  void definitionLeadsFromTheStringOfADataMemberToTheStartOfTheKitItNames() {
    assertEquals(List.of(new EditorQuery.Range(PATH, 0, 0)), named("kits/wa|ll.aekit"));
    String library = ".ae/libraries/locked";
    assertEquals(
        List.of(new EditorQuery.Range(library + "/data/deck.aekit", 0, 0)),
        named("fixture.halls:de|ck.aekit"));
    assertEquals(List.of(), named("kits/no|ne.aekit"));
    assertEquals(List.of(), named("fixture.none:de|ck.aekit"));
    assertEquals(List.of(), named("heights|.json"));
    assertEquals(List.of(), named("kits/wall.aekit\" |"));
  }

  @Test
  void offersTheKeysAndNamesOfACellAfterTheFirst() {
    String cells = "part a { cells = [ { at = [0, 0, 0] role = rail } { at = [0, 0, 1] | } ] }";
    assertEquals(List.of("role"), labels(cells));
    assertEquals(
        List.of("deck", "rail"),
        labels(KIT.replace("role = rail }", "role = rail } { role = | }")));
  }

  @Test
  void offersTheKeysOfACellThatIsStillOpenWithoutThoseOfTheNext() {
    String next = "\n    { at = [0, 1, 0] role = rail }\n  ]\n}\n";
    assertEquals(List.of("at", "role"), labels("part a {\n  cells = [\n    { |" + next));
    assertEquals(List.of("at"), labels("part a {\n  cells = [\n    { a|" + next));
    assertEquals(List.of("role"), labels("part a {\n  cells = [\n    { at = [0, 0, 0] ro|" + next));
  }

  @Test
  void offersTheKeysOfTheCellThatFollowsAnOpenOne() {
    String open = "part a {\n  cells = [\n    { at = [0, 0, 0]\n";

    assertEquals(List.of("at"), labels(open + "    { role = rail | }\n  ]\n}\n"));
    // The cell after two open ones.
    assertEquals(
        List.of("at"), labels(open + "    { at = [0, 0, 1]\n    { role = rail | }\n  ]\n}\n"));
  }

  @Test
  void aCellWithBracesInItAnswersAsAWholeCell() {
    for (String at : List.of("{}", "{ x = 0 y = 1 z = 2 }")) {
      String kit = KIT.replace("at = [0, 0, 0]", "at = " + at);
      String marked = kit.replace("role = rail", "role = ra|il");

      assertEquals(
          List.of("role rail", "Block `minecraft:lantern[hanging=true]`"), hover(marked), at);
      assertEquals(List.of("rail"), definition(marked), at);
      assertEquals(
          List.of(kit.indexOf("rail ="), kit.indexOf("rail }")),
          references(marked, EditorQuery.Declaration.INCLUDE),
          at);
      assertEquals(List.of("rail"), labels(kit.replace("role = rail", "role = ra|")), at);
    }
  }

  @Test
  void offersTheRolesBetweenBracesWrittenAsARole() {
    assertEquals(
        List.of("deck", "rail"),
        labels(KIT.replace("at = [0, 0, 0] role = rail", "role = { | } at = [0, 0, 0]")));
  }

  @Test
  void aCellStartedInsideAnotherAnswersByWhetherTheOuterOneIsClosed() {
    // While the outer cell is open, it ends where the inner one starts and takes none of its keys.
    assertEquals(List.of("role"), labels(KIT.replace("role = rail }", "| { role = rail }")));
    assertEquals(
        List.of("deck", "rail"), labels(KIT.replace("role = rail }", "role = rail { role = | }")));
    // Once it is closed it is one cell, and a key written in the inner braces is read as its own.
    assertEquals(
        List.of("role rail", "Block `minecraft:lantern[hanging=true]`"),
        hover(KIT.replace("role = rail }", "{ role = ra|il } }")));
  }

  /// Looking for each open cell's closing brace to the end of the value takes many minutes on this
  /// kit.
  @Test
  void aHoverAmongManyOpenCellsGoesThroughThePartOnce() {
    String kit =
        KIT + "part p {\n  cells = [\n" + "    { role = rail at = [\n".repeat(100_000) + "  ]\n}\n";
    var queries = new EditorQueries(result(kit, metadata()));
    int last = kit.lastIndexOf("rail");

    assertTimeoutPreemptively(
        Duration.ofSeconds(30),
        () -> assertEquals("role rail", queries.hover(PATH, last).orElseThrow().doc().title()));
  }

  @Test
  void offersNoNameInsideTheQuotesOfARoleOrAnElse() {
    assertEquals(List.of(), labels(KIT.replace("role = rail", "role = \"ra|\"")));
    assertEquals(List.of(), labels(KIT.replace("else = post", "else = \"po|\"")));
  }

  @Test
  void offersNoPropertyThatIsGivenAfterTheCursor() {
    assertEquals(
        List.of("waterlogged"), labels("brace a { flat = \"minecraft:lantern[|,hanging=true]\" }"));
  }

  @Test
  void aRepeatedRoleLeadsToItsFirstDeclaration() {
    String kit =
        "kit a { roles = { r = \"minecraft:stone\" r = \"minecraft:stone\" } legend = { d = r } }";

    assertEquals(List.of(kit.indexOf("r = ")), starts(kit.replace("d = r }", "d = |r }")));
  }

  @Test
  void referencesOfAPartLeaveOutTheRoleAndTheBraceOfItsName() {
    String kit =
        """
        kit a { roles = { w = "minecraft:stone" } legend = { d = w } }
        brace w { flat = "minecraft:stone" }
        part w { cells = [ { at = [0, 0, 0] role = w } ] }
        part arm { cells = [] else = w }
        """;

    assertEquals(
        List.of(kit.indexOf("w { cells"), kit.lastIndexOf('w')),
        references(kit.replace("part w", "part |w"), EditorQuery.Declaration.INCLUDE));
  }

  @Test
  void hoverOverARoleGivesEveryLetterThatPaintsIt() {
    assertEquals(
        List.of("role deck", "Block `minecraft:stone`", "Letters `d`", "Letters `e`"),
        hover(KIT.replace("d = deck", "d = de|ck e = deck")));
  }

  /// A kit can have a finding on every row, and a hover looks for its own among them all. Going
  /// through the text or its tokens once for each finding takes many minutes on this kit.
  @Test
  void aHoverAmongManyFindingsGoesThroughTheKitOnce() {
    int rows = 200_000;
    String kit = "section s {\n  rows = [\n" + "    \"x\"\n".repeat(rows) + "  ]\n}\n";
    List<EditorResult.Diagnostic> findings =
        IntStream.range(0, rows)
            .<Finding>mapToObj(row ->
                new Finding.Named(
                    Code.KIT_BLOCK,
                    Cause.UNLISTED_BLOCK,
                    new Place.Position(PATH, row + 3, 5),
                    "x"))
            .map(found -> new EditorResult.Diagnostic(found, Finding.Standing.of(found, Set.of())))
            .toList();
    var queries =
        new EditorQueries(result(kit, metadata()).withKits(Map.of(PATH, source(kit)), findings));
    int last = kit.lastIndexOf("\"x\"");

    assertTimeoutPreemptively(
        Duration.ofSeconds(30),
        () ->
            assertEquals(
                "AE2601 unlisted_block", queries.hover(PATH, last).orElseThrow().doc().title()));
  }

  /// Where definition leads at the cursor in the string of a reader's data member.
  private static List<EditorQuery.Range> named(String marked) {
    var cursor = new Marked("reader tablet {\n  data = \"" + marked + "\"\n}\n");
    var kind =
        new EditorResult.Kind(
            "fixture.shapes",
            "reader",
            Map.of("data", "DATA_FILE"),
            List.of(),
            List.of(),
            Optional.empty(),
            Set.of(),
            Map.of(),
            Map.of(),
            Optional.empty());
    String library = ".ae/libraries/locked";
    var metadata =
        new EditorResult.Metadata(
            List.of(kind),
            Map.of(),
            List.of(),
            List.of(),
            EditorResult.BlockStates.NONE,
            Map.of("fixture.halls", library));
    var sources = new LinkedHashMap<String, EditorResult.Source>();
    sources.put("site.ae", source("site yard {\n  uses = [\"fixture.shapes\"]\n}\n"));
    sources.put("reader.ae", source(cursor.text()));
    var files =
        Stream.of(PATH, "data/heights.json", library + "/data/deck.aekit")
            .map(path -> new EditorResult.Input("data", path, Optional.of("0".repeat(64))))
            .toList();
    var result =
        new EditorResult(
            List.of(),
            sources,
            List.of(),
            Optional.of(files),
            Optional.of(metadata),
            Optional.empty(),
            status());
    return new EditorQueries(result).definition("reader.ae", cursor.offset());
  }

  private static EditorResult.Source source(String text) {
    return new EditorResult.Source(text.getBytes(StandardCharsets.UTF_8));
  }

  private static EditorResult.Status status() {
    return new EditorResult.Status(
        new EditorResult.Stored.Unselected(), new EditorResult.Stored.Unselected(), List.of());
  }

  /// The words a definition at the cursor leads to.
  private static List<String> definition(String marked) {
    var cursor = new Marked(marked);
    var result = result(cursor.text(), metadata());
    return new EditorQueries(result)
        .definition(PATH, cursor.offset()).stream()
            .map(range -> cursor.text().substring(range.start(), range.end()))
            .toList();
  }

  private static List<Integer> starts(String marked) {
    var cursor = new Marked(marked);
    var result = result(cursor.text(), metadata());
    return new EditorQueries(result)
        .definition(PATH, cursor.offset()).stream().map(EditorQuery.Range::start).toList();
  }

  private static List<Integer> references(String marked, EditorQuery.Declaration include) {
    var cursor = new Marked(marked);
    var result = result(cursor.text(), metadata());
    return new EditorQueries(result)
        .references(PATH, cursor.offset(), include).stream().map(EditorQuery.Range::start).toList();
  }

  /// The title of the hover at the cursor, and then each item of its sections after its heading.
  /// The keys an entry lists are left out.
  private static List<String> hover(String marked) {
    var cursor = new Marked(marked);
    var result = result(cursor.text(), metadata());
    Optional<EditorQuery.Hover> hover = new EditorQueries(result).hover(PATH, cursor.offset());
    var said = new ArrayList<String>();
    hover.ifPresent(found -> {
      said.add(found.doc().title());
      found.doc().sections().stream()
          .filter(section -> !section.heading().equals("Keys"))
          .forEach(
              section -> section.items().forEach(item -> said.add(section.heading() + " " + item)));
    });
    return said;
  }

  private static List<String> labels(String marked) {
    var cursor = new Marked(marked);
    var result = result(cursor.text(), metadata());
    return new EditorQueries(result)
        .completion(PATH, cursor.offset()).stream().map(EditorQuery.Completion::label).toList();
  }

  /// A text with the cursor where `|` stands.
  private record Marked(String text, int offset) {
    Marked(String marked) {
      this(marked.replaceFirst("\\|", ""), marked.indexOf('|'));
    }
  }

  private static EditorResult.Metadata metadata() {
    var lantern = new LinkedHashMap<String, List<String>>();
    lantern.put("hanging", List.of("false", "true"));
    lantern.put("waterlogged", List.of("false", "true"));
    return new EditorResult.Metadata(
        List.of(),
        Map.of(),
        List.of("minecraft:lantern", "minecraft:stone"),
        List.of(),
        new EditorResult.BlockStates(Map.of("minecraft:lantern", lantern)));
  }

  private static EditorResult result(String kit, EditorResult.@Nullable Metadata metadata) {
    return new EditorResult(
            List.of(),
            Map.of(),
            List.of(),
            Optional.empty(),
            Optional.ofNullable(metadata),
            Optional.empty(),
            status())
        .withKits(Map.of(PATH, source(kit)), List.of());
  }
}
