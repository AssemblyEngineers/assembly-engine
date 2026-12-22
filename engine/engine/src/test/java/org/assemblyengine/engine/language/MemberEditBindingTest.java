package org.assemblyengine.engine.language;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.MemberEdit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Checks that an edit binds to the same values as its canonical spelling.
class MemberEditBindingTest {
  @TempDir Path directory;
  private static final String SITE =
      "site hall { language = 1 dimension = \"minecraft:overworld\" "
          + "bounds = { min = [0, 0, 0] max = [9, 9, 9] } uses = [\"example.roads\"] }\n";

  private static Site bind(String source, Kinds kinds) {
    var files =
        Map.of(
            "site.ae",
            SITE.getBytes(StandardCharsets.UTF_8),
            "design.ae",
            source.getBytes(StandardCharsets.UTF_8));
    Outcome<Site> result = TestSites.compile(files, kinds);
    return (Site) assertInstanceOf(Outcome.Done.class, result, result.toString()).value();
  }

  @Test
  void appliesEditAndRebindsNumberWithoutChangingOtherMember() {
    var kinds =
        TestSites.declaredKinds(
            Map.of(
                "example.roads",
                Map.of(
                    "junction",
                    Map.of(
                        "member", Kinds.Declared.required(Kinds.Type.NUMBER),
                        "other", Kinds.Declared.required(Kinds.Type.INTEGER)))),
            Map.of());
    String source = "# before\njunction hub { member = 1 other = 7 }\n# after\n";
    var declaration = new MemberEdit.Declaration("NUMBER", false, List.of(), List.of());
    var result =
        new Engine(Path.of("."))
            .printMember(
                "design.ae",
                source.getBytes(StandardCharsets.UTF_8),
                new Place.Position("design.ae", 2, 1),
                Map.of("member", declaration),
                "member",
                new JsonString("6/8"),
                List.of(),
                Map.of(),
                Map.of());
    var edit = assertInstanceOf(MemberEdit.Edited.class, result);
    assertEquals(new Place.Position("design.ae", 2, 38), edit.end());
    String applied = "# before\n" + edit.block() + "\n# after\n";
    Site actual = bind(applied, kinds);
    Site expected = bind("junction hub { member = 3/4 other = 7 }", kinds);
    assertEquals(
        expected.extensions().getFirst().members(), actual.extensions().getFirst().members());
  }

  @Test
  void capturedDataExcludesDirectoriesAndLinks() throws IOException {
    Path data = Files.createDirectory(directory.resolve("data"));
    Files.writeString(data.resolve("file"), "content");
    Files.createDirectory(data.resolve("folder"));
    Files.createSymbolicLink(data.resolve("link"), Path.of("file"));
    Files.createSymbolicLink(data.resolve("linkdir"), Path.of("folder"));
    var inputs =
        SiteDirectory.captureData(directory, List.of()).bytes().keySet().stream()
            .map(path -> new EditorResult.Input("data", path, java.util.Optional.of("digest")))
            .toList();
    var declaration = new MemberEdit.Declaration("DATA_FILE", true, List.of(), List.of());
    var engine = new Engine(directory);
    var source = "block name {}".getBytes(StandardCharsets.UTF_8);
    var start = new Place.Position("design.ae", 1, 1);
    for (String absent : List.of("missing", "folder", "link", "linkdir/file")) {
      assertInstanceOf(
          MemberEdit.InvalidValue.class,
          engine.printMember(
              "design.ae",
              source,
              start,
              Map.of("member", declaration),
              "member",
              new JsonString(absent),
              inputs,
              Map.of(),
              Map.of()));
    }
    assertInstanceOf(
        MemberEdit.Edited.class,
        engine.printMember(
            "design.ae",
            source,
            start,
            Map.of("member", declaration),
            "member",
            new JsonString("file"),
            inputs,
            Map.of(),
            Map.of()));
    String library = ".ae/libraries/locked";
    String path = library + "/design.ae";
    var libraryInput =
        new EditorResult.Input("data", library + "/data/file", java.util.Optional.of("digest"));
    assertInstanceOf(
        MemberEdit.Edited.class,
        engine.printMember(
            path,
            source,
            new Place.Position(path, 1, 1),
            Map.of("member", declaration),
            "member",
            new JsonString("file"),
            List.of(libraryInput),
            Map.of(library, List.of()),
            Map.of()));
    assertInstanceOf(
        MemberEdit.InvalidValue.class,
        engine.printMember(
            path,
            source,
            new Place.Position(path, 1, 1),
            Map.of("member", declaration),
            "member",
            new JsonString("file"),
            inputs,
            Map.of(library, List.of()),
            Map.of()));
  }

  @Test
  void printsAStringThatNamesALibrarysFile() {
    String library = ".ae/libraries/locked";
    var input =
        new EditorResult.Input("data", library + "/data/file", java.util.Optional.of("digest"));
    var declaration = new MemberEdit.Declaration("DATA_FILE", true, List.of(), List.of());

    var result =
        new Engine(directory)
            .printMember(
                "design.ae",
                "block name {}".getBytes(StandardCharsets.UTF_8),
                new Place.Position("design.ae", 1, 1),
                Map.of("member", declaration),
                "member",
                new JsonString("fixture.halls:file"),
                List.of(input),
                Map.of(library, List.of()),
                Map.of("fixture.halls", library));

    var edited = assertInstanceOf(MemberEdit.Edited.class, result);
    assertEquals(java.util.Optional.of("\"fixture.halls:file\""), edited.text());
  }
}
