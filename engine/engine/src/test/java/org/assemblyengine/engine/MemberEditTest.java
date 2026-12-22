package org.assemblyengine.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.MemberEdit;
import org.junit.jupiter.api.Test;

/// Checks the engine facade's canonical member edits.
class MemberEditTest {
  private final Engine engine = new Engine(Path.of("."));
  private final Place.Position start = new Place.Position("test.ae", 1, 1);

  @Test
  void aProposalValidatesAllValuesBeforeRewritingTheBlock() {
    var number = new MemberEdit.Declaration("NUMBER", false, List.of(), List.of());
    var integer = new MemberEdit.Declaration("INTEGER", false, List.of(), List.of());
    var declarations = Map.of("width", number, "height", integer);
    byte[] source = "block name { width = 1 # kept\n height = 2 }".getBytes(StandardCharsets.UTF_8);
    var edited =
        assertInstanceOf(
            MemberEdit.Edited.class,
            engine.printProposal(
                "test.ae",
                source,
                start,
                declarations,
                Map.of("width", "6/8", "height", "7"),
                List.of(),
                Map.of(),
                Map.of()));
    assertEquals("block name {\n  width = 3/4\n  # kept\n  height = 7\n}", edited.block());
    assertInstanceOf(
        MemberEdit.InvalidValue.class,
        engine.printProposal(
            "test.ae",
            source,
            start,
            declarations,
            Map.of("width", "6/8", "height", "bad"),
            List.of(),
            Map.of(),
            Map.of()));
    assertInstanceOf(
        MemberEdit.UnknownMember.class,
        engine.printProposal(
            "test.ae",
            source,
            start,
            declarations,
            Map.of("missing", "1"),
            List.of(),
            Map.of(),
            Map.of()));
  }

  @Test
  void scratchInsertsACanonicalBlockAtTheEnd() {
    var declaration = new MemberEdit.Declaration("NUMBER", false, List.of(), List.of());
    byte[] source = "block first {}\n".getBytes(StandardCharsets.UTF_8);
    var result =
        assertInstanceOf(
            MemberEdit.Edited.class,
            engine.printScratch(
                "test.ae",
                source,
                "block",
                "next",
                Map.of("width", declaration),
                Map.of("width", "6/8"),
                List.of(),
                Map.of(),
                Map.of()));
    assertEquals(new Place.Position("test.ae", 2, 1), result.start());
    assertEquals(result.start(), result.end());
    assertEquals("\nblock next {\n  width = 3/4\n}\n", result.block());
  }

  @Test
  void proposalRejectsMalformedRecordsAndBoxes() {
    var fields = List.of(new EditorResult.Field("length", "INTEGER", List.of()));
    var record = new MemberEdit.Declaration("RECORDS", false, List.of(), fields);
    var box = new MemberEdit.Declaration("BOX", false, List.of(), List.of());
    byte[] source = "block name {}".getBytes(StandardCharsets.UTF_8);
    var declarations = Map.of("rows", record, "box", box);
    assertInstanceOf(
        MemberEdit.InvalidValue.class,
        engine.printProposal(
            "test.ae",
            source,
            start,
            declarations,
            Map.of("rows", "[{ length = 2 extra = 3 }]"),
            List.of(),
            Map.of(),
            Map.of()));
    assertInstanceOf(
        MemberEdit.InvalidValue.class,
        engine.printProposal(
            "test.ae",
            source,
            start,
            declarations,
            Map.of("box", "{ min = [0, 0, 0] max = [1, 1, 1] extra = 0 }"),
            List.of(),
            Map.of(),
            Map.of()));
    assertInstanceOf(
        MemberEdit.Edited.class,
        engine.printProposal(
            "test.ae",
            source,
            start,
            declarations,
            Map.of("rows", "[{ length = 2 }]"),
            List.of(),
            Map.of(),
            Map.of()));
  }

  private MemberEdit edit(
      String source,
      String type,
      boolean optional,
      org.assemblyengine.canonical.json.JsonValue value,
      List<EditorResult.Input> inputs) {
    var declaration = new MemberEdit.Declaration(type, optional, List.of(), List.of());
    return engine.printMember(
        "test.ae",
        source.getBytes(StandardCharsets.UTF_8),
        start,
        Map.of("member", declaration),
        "member",
        value,
        inputs,
        Map.of(),
        Map.of());
  }

  @Test
  void writesReducedFractionAndPreservesNeighboringEntries() {
    var result =
        assertInstanceOf(
            MemberEdit.Edited.class,
            edit(
                "block name { member = 1 other = 2 }",
                "NUMBER",
                false,
                new JsonString("6/8"),
                List.of()));
    assertEquals(Optional.of("3/4"), result.text());
    assertEquals("block name {\n  member = 3/4\n  other = 2\n}", result.block());
  }

  @Test
  void hoistsNestedCommentsAndAppendsAfterTrailingComments() {
    var removed =
        assertInstanceOf(
            MemberEdit.Edited.class,
            edit(
                "block name { member = [ # first\n 1, # second\n 2 ] other = 3 }",
                "POSITIONS",
                true,
                JsonNull.NULL,
                List.of()));
    assertEquals("block name {\n  # first\n  # second\n  other = 3\n}", removed.block());
    var last =
        assertInstanceOf(
            MemberEdit.Edited.class,
            edit(
                "block name { member = [ # retained\n 1 ] }",
                "POSITIONS",
                true,
                JsonNull.NULL,
                List.of()));
    assertEquals("block name {\n  # retained\n}", last.block());
    var replaced =
        assertInstanceOf(
            MemberEdit.Edited.class,
            edit(
                "block name { member = { # one\n field = [ # two\n 1 ] } }",
                "NUMBER",
                true,
                new JsonString("2.00"),
                List.of()));
    assertEquals("block name {\n  # one\n  # two\n  member = 2.0\n}", replaced.block());
    assertEquals(Optional.of("2.0"), replaced.text());
    var added =
        assertInstanceOf(
            MemberEdit.Edited.class,
            edit("block name { # trailing\n }", "NUMBER", true, new JsonString("1.50"), List.of()));
    assertEquals("block name {\n  # trailing\n  member = 1.5\n}", added.block());
  }

  @Test
  void acceptsOnlyPresentCapturedDataInputs() {
    String source = "block name {}";
    var present = new EditorResult.Input("data", "data/map.bin", Optional.of("digest"));
    var missing = new EditorResult.Input("data", "data/map.bin", Optional.empty());
    assertInstanceOf(
        MemberEdit.Edited.class,
        edit(source, "DATA_FILE", true, new JsonString("map.bin"), List.of(present)));
    assertInstanceOf(
        MemberEdit.InvalidValue.class,
        edit(source, "DATA_FILE", true, new JsonString("map.bin"), List.of(missing)));
    assertInstanceOf(
        MemberEdit.InvalidValue.class,
        edit(source, "DATA_FILE", true, new JsonString("../map.bin"), List.of(present)));
    var wrongKind = new EditorResult.Input("disk", "data/map.bin", Optional.of("digest"));
    assertInstanceOf(
        MemberEdit.InvalidValue.class,
        edit(source, "DATA_FILE", true, new JsonString("map.bin"), List.of(wrongKind)));
  }

  @Test
  void reportsRequiredAndUnknownMembersAndNumberBounds() {
    assertInstanceOf(
        MemberEdit.RequiredMember.class,
        edit("block name {}", "NUMBER", false, JsonNull.NULL, List.of()));
    assertInstanceOf(
        MemberEdit.InvalidValue.class,
        edit("block name {}", "NUMBER", true, new JsonString("9223372036854775808"), List.of()));
    assertInstanceOf(
        MemberEdit.InvalidValue.class,
        edit("block name {}", "NUMBER", true, new JsonString("1/0"), List.of()));
    var unknown =
        engine.printMember(
            "test.ae",
            "block name {}".getBytes(StandardCharsets.UTF_8),
            start,
            Map.of(),
            "member",
            new JsonInteger(1),
            List.of(),
            Map.of(),
            Map.of());
    assertInstanceOf(MemberEdit.UnknownMember.class, unknown);
    var integer =
        assertInstanceOf(
            MemberEdit.Edited.class,
            edit("block name {}", "NUMBER", true, new JsonString("4"), List.of()));
    assertEquals(Optional.of("4"), integer.text());
  }
}
