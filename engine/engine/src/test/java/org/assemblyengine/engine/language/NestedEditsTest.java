package org.assemblyengine.engine.language;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.MemberEdit;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.NestedBlock;
import org.junit.jupiter.api.Test;

/// Tool edits keep the written tree, including comments and element qualifiers.
class NestedEditsTest {
  private static final String PATH = "song/design.ae";
  private static final Place.Position START = new Place.Position(PATH, 1, 1);
  private static final String SOURCE =
      """
      sequence dawn {
        count = 9
        pulse high { beats = 4 # first
          pulse echo { beats = 2 target = song.dusk }
        }
        pulse low { beats = 3 }
      }\
      """;
  private static final String ROWS =
      "[{ key = dawn_high beats = 4 }, "
          + "{ key = dawn_high_echo parent = dawn_high beats = 7 target = dusk }, "
          + "{ key = dawn_low beats = 3 }]";
  private static final NestedBlock PULSE =
      new NestedBlock(
          new Name("sequence"),
          new Name("steps"),
          new Name("pulse"),
          new Name("key"),
          true,
          Map.of(new Name("pulse"), new Name("parent")));
  private static final Map<String, MemberEdit.Declaration> MEMBERS =
      Map.of(
          "steps",
              new MemberEdit.Declaration(
                  "RECORDS",
                  false,
                  List.of(),
                  List.of(
                      new EditorResult.Field("key", "NAME", false, List.of()),
                      new EditorResult.Field("parent", "NAME", true, List.of()),
                      new EditorResult.Field("beats", "INTEGER", false, List.of()),
                      new EditorResult.Field("target", "ELEMENT", true, List.of())),
                  List.of(PULSE)),
          "count", new MemberEdit.Declaration("INTEGER", false, List.of(), List.of()));

  private static MemberEdit proposal(Map<String, String> edits) {
    return MemberPrinter.proposal(
        PATH,
        SOURCE.getBytes(StandardCharsets.UTF_8),
        START,
        MEMBERS,
        edits,
        List.of(),
        Map.of(),
        Map.of());
  }

  @Test
  void keepsOriginalSpellingForBothFormsOfToolEdit() {
    var changed = assertInstanceOf(MemberEdit.Edited.class, proposal(Map.of("steps", ROWS)));
    assertEquals(SOURCE.replace("beats = 2", "beats = 7"), changed.block());
    var rows =
        new JsonArray(
            List.of(
                new JsonObject(
                    Map.of("key", new JsonString("dawn_high"), "beats", new JsonInteger(4))),
                new JsonObject(
                    Map.of(
                        "key",
                        new JsonString("dawn_high_echo"),
                        "parent",
                        new JsonString("dawn_high"),
                        "beats",
                        new JsonInteger(7),
                        "target",
                        new JsonString("dusk"))),
                new JsonObject(
                    Map.of("key", new JsonString("dawn_low"), "beats", new JsonInteger(3)))));
    var result =
        MemberPrinter.edit(
            PATH,
            SOURCE.getBytes(StandardCharsets.UTF_8),
            START,
            MEMBERS,
            "steps",
            rows,
            List.of(),
            Map.of(),
            Map.of());
    assertEquals(changed.block(), assertInstanceOf(MemberEdit.Edited.class, result).block());
    var count = assertInstanceOf(MemberEdit.Edited.class, proposal(Map.of("count", "5")));
    assertEquals(SOURCE.replace("count = 9", "count = 5"), count.block());
  }

  @Test
  void refusesChangesToPathsParentsOrStructureAndStrayBlocks() {
    for (String rows :
        List.of(
            ROWS.replace("dawn_high_echo", "dawn_high_new"),
            ROWS.replace("parent = dawn_high", "parent = dawn_low"),
            ROWS.replace(" target = dusk", ""),
            ROWS.replace("beats = 4", "beats = 4 pulse hidden {}"),
            "[]",
            ROWS + " pulse hidden {}")) {
      assertInstanceOf(MemberEdit.InvalidValue.class, proposal(Map.of("steps", rows)));
    }
  }
}
