package org.assemblyengine.engine.language.explain;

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
import java.util.regex.Pattern;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.command.Guide;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.engine.editor.EditorResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// Holds every statement of the guide's page to the compiler. A reader who knows nothing else
/// writes what the page says, so a wrong sentence costs a wrong design.
class GuidePageTest {
  private static final int PAGE_LIMIT_BYTES = 6_000;
  private static final Pattern EXAMPLE = Pattern.compile("```\n(.*?)```", Pattern.DOTALL);
  private static final String FLOOR = cells("floor", "[0, 64, 0]", "[15, 64, 15]");

  @TempDir Path folder;

  @BeforeEach
  void createWorld() throws IOException {
    folder = folder.toRealPath();
    write("world.ae", "world hall { format = 2 language = 1 }\n");
    write("world.lock", "{\"components\":{},\"libraries\":{}}\n");
    write(".ae-world/format.json", "{\"features\":[],\"format\":2,\"world\":\"hall\"}");
    write(
        "bay/assembly.ae",
        """
        assembly bay {
          dimension = "minecraft:overworld"
          bounds = { min = [0, 60, 0] max = [31, 90, 31] }
        }
        """);
  }

  @Test
  void everyExampleOfThePageCompiles() throws IOException {
    List<String> examples = examples(GuidePage.language("bay"));

    assertEquals(2, examples.size());
    for (int at = 0; at < examples.size(); at++) write("bay/example" + at + ".ae", examples.get(at));
    assertEquals(List.of(), problems());
    assertEquals(
        List.of("bay.corner", "bay.floor", "bay.gate_left", "bay.gate_right"), names());
  }

  @Test
  void everyExampleOfABuiltInKindParses() throws IOException {
    for (GuideKinds.Entry entry : GuideKinds.builtIn()) {
      if (entry.word().equals("site") || entry.word().equals("settings")) continue;
      write("bay/example.ae", entry.example() + "\n");
      assertFalse(problems().contains("AE1001"), entry.title() + "\n" + entry.example());
    }
  }

  @Test
  void aDesignIsReadFromSubfoldersAndNotFromOutside() throws IOException {
    write("bay/walls/north.ae", FLOOR);
    write("stray.ae", "this is no design");

    assertEquals(List.of(), problems());
    assertEquals(List.of("bay.floor"), names());
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        // A comma between members.
        "cells a { box = { min = [0, 64, 0] max = [1, 64, 1] }, block = \"minecraft:stone\" }",
        // A missing comma, then one too many, in a list.
        "cells a { box = { min = [0 64 0] max = [1, 64, 1] } block = \"minecraft:stone\" }",
        "cells a { box = { min = [0, 64, 0,] max = [1, 64, 1] } block = \"minecraft:stone\" }",
        // A block id without quotes.
        "cells a { box = { min = [0, 64, 0] max = [1, 64, 1] } block = minecraft:stone }",
        // Another kind of comment.
        "// A floor.\n",
        // Names with a capital letter, a dash or a leading digit.
        "cells A { box = { min = [0, 64, 0] max = [1, 64, 1] } block = \"minecraft:stone\" }",
        "cells a-b { box = { min = [0, 64, 0] max = [1, 64, 1] } block = \"minecraft:stone\" }",
        "cells 1a { box = { min = [0, 64, 0] max = [1, 64, 1] } block = \"minecraft:stone\" }",
        // Half a block.
        "cells a { box = { min = [0.5, 64, 0] max = [1, 64, 1] } block = \"minecraft:stone\" }",
      })
  void whatThePageForbidsIsRefused(String design) throws IOException {
    write("bay/a.ae", design);

    assertTrue(problems().getFirst().startsWith("AE1"), problems().toString());
  }

  @Test
  void aNameIsUsedOnceOverFilesAndKinds() throws IOException {
    write("bay/a.ae", FLOOR);
    write("bay/b.ae", cells("floor", "[0, 70, 0]", "[1, 70, 1]"));
    assertFalse(problems().isEmpty());

    write("bay/b.ae", "protection floor { box = { min = [0, 70, 0] max = [1, 70, 1] } }\n");
    assertFalse(problems().isEmpty());

    write("bay/b.ae", "");
    assertEquals(List.of(), problems());
  }

  @Test
  void bothFormsOfABoxCoverTheSameBlocks() throws IOException {
    write("bay/a.ae", FLOOR);
    var corners = boxOf("bay.floor");
    write(
        "bay/a.ae",
        "cells floor { box = { at = [0, 64, 0] size = [16, 1, 16] } block = \"minecraft:stone\" }");

    assertEquals(corners.value(), boxOf("bay.floor").value());
  }

  @Test
  void aBoxOutsideTheBoundsIsRefused() throws IOException {
    write("bay/a.ae", cells("far", "[0, 64, 0]", "[32, 64, 0]"));

    assertFalse(problems().isEmpty());
  }

  @Test
  void elementsMayOverlapInOneFileAndTouchInTwo() throws IOException {
    write("bay/a.ae", FLOOR + cells("patch", "[2, 64, 2]", "[3, 64, 3]"));
    write("bay/b.ae", cells("beside", "[16, 64, 0]", "[17, 64, 0]"));

    assertEquals(List.of(), problems());
  }

  @Test
  void thePageAndTheBuiltInKindsStayShort() throws IOException {
    for (Guide guide : List.of(insideAWorld(), outsideAWorld())) {
      int bytes = guide.text().getBytes(StandardCharsets.UTF_8).length;
      assertTrue(bytes < PAGE_LIMIT_BYTES, "the guide has " + bytes + " bytes");
    }
  }

  @Test
  void onlyAFolderWithoutAWorldSaysHowToStartOne() throws IOException {
    assertTrue(outsideAWorld().text().contains("`ae world create --help`"));
    assertTrue(outsideAWorld().text().contains("`<assembly>/`"));
    assertFalse(insideAWorld().text().contains("ae world create"));
    assertTrue(insideAWorld().text().contains("`bay/`"));
  }

  private Guide insideAWorld() throws IOException {
    return done(new Engine(WorldLayout.open(folder)).guide(everything()));
  }

  private static Guide outsideAWorld() {
    return done(GuideText.withoutWorld(everything()));
  }

  private static Guide done(Outcome<Guide> outcome) {
    return ((Outcome.Done<Guide>) outcome).value();
  }

  private static Guide.Query everything() {
    return new Guide.Query("1.2.3", List.of(), Guide.Detail.LISTED);
  }

  private static List<String> examples(String page) {
    var examples = new ArrayList<String>();
    var found = EXAMPLE.matcher(page);
    while (found.find()) examples.add(found.group(1));
    return examples;
  }

  private static String cells(String name, String min, String max) {
    return "cells "
        + name
        + " { box = { min = "
        + min
        + " max = "
        + max
        + " } block = \"minecraft:stone\" }\n";
  }

  private List<String> problems() throws IOException {
    return compiled().findings().stream()
        .map(diagnostic -> diagnostic.finding().code().text())
        .toList();
  }

  private List<String> names() throws IOException {
    return compiled().bound().orElseThrow().elements().stream()
        .map(EditorResult.Element::name)
        .sorted()
        .toList();
  }

  private EditorResult.Value boxOf(String name) throws IOException {
    return compiled().bound().orElseThrow().elements().stream()
        .filter(element -> element.name().equals(name))
        .map(element -> element.members().get("box"))
        .findFirst()
        .orElseThrow();
  }

  private EditorResult compiled() throws IOException {
    return new Engine(WorldLayout.open(folder))
        .compileForEditor(new EditorInputs(Optional.empty(), Optional.empty()), Map.of());
  }

  private void write(String path, String text) throws IOException {
    Path file = folder.resolve(path);
    Files.createDirectories(file.getParent());
    Files.writeString(file, text);
  }
}
