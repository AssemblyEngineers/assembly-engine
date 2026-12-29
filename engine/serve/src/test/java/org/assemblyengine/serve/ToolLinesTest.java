package org.assemblyengine.serve;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.ReadResult;
import org.junit.jupiter.api.Test;

/// Pins the limits the front holds a worker's range lines to, through the check the router makes of
/// a whole message.
class ToolLinesTest {
  /// Whether the router would pass on a response whose handle-bearing result has these lines.
  private static boolean passes(String lines) {
    String body = "{\"id\":1,\"result\":{\"handles\":[],\"overlay\":[],\"lines\":" + lines + "}}";
    return ToolOverlay.valid(Messages.sent(body.getBytes(StandardCharsets.UTF_8)).orElseThrow());
  }

  private static String line(String range, String start, String cells) {
    return "{\"range\":\"" + range + "\",\"start\":" + start + ",\"cells\":[" + cells + "]}";
  }

  private static boolean cells(String cells) {
    return passes("[" + line("a", "0", cells) + "]");
  }

  /// A row of cells along x.
  private static String row(int length) {
    return IntStream.range(0, length)
        .mapToObj(x -> "[" + x + ",0,0]")
        .collect(Collectors.joining(","));
  }

  @Test
  void aCellIsThreeIntegersInTheWorld() {
    assertEquals(true, cells("[30000000,-30000000,30000000]"));
    assertEquals(false, cells("[30000001,0,0]"));
    assertEquals(false, cells("[0,-30000001,0]"));
    assertEquals(false, cells("[0,0,30000001]"));
    assertEquals(false, cells("[0,0]"));
    assertEquals(false, cells("[0,0,0,0]"));
    assertEquals(false, cells("[0,0,\"0\"]"));
    assertEquals(false, cells("0"));
  }

  @Test
  void theNextCellIsAnotherOneAtMostOneAwayInPlan() {
    assertEquals(true, cells("[0,0,0],[1,0,1],[1,5,1],[0,0,0]"));
    assertEquals(false, cells("[0,0,0],[0,0,0]"));
    assertEquals(false, cells("[0,0,0],[2,0,0]"));
    assertEquals(false, cells("[0,0,0],[0,0,-2]"));
    assertEquals(false, cells("[0,0,0],[1,0,0],[3,0,0]"));
  }

  @Test
  void theLinesOfAStateShareTheirCellsAndTheirRangesDiffer() {
    String one = line("a", "0", row(1));

    assertEquals(true, passes("[]"));
    assertEquals(true, passes("[" + line("a", "0", row(65_536)) + "]"));
    assertEquals(false, passes("[" + line("a", "0", row(65_537)) + "]"));
    assertEquals(true, passes("[" + line("b", "0", row(65_535)) + "," + one + "]"));
    assertEquals(false, passes("[" + line("b", "0", row(65_536)) + "," + one + "]"));
    assertEquals(false, passes("[" + one + "," + one + "]"));
  }

  @Test
  void aLineHasExactlyItsThreeMembersAndAStationForEachCell() {
    assertEquals(true, passes("[" + line("a", "9223372036854775806", row(2)) + "]"));
    assertEquals(false, passes("[" + line("a", "9223372036854775807", row(2)) + "]"));
    assertEquals(true, passes("[" + line("a", "-9223372036854775808", row(2)) + "]"));
    assertEquals(false, passes("[" + line("a", "0", "") + "]"));
    assertEquals(false, passes("[" + line("A", "0", row(1)) + "]"));
    assertEquals(false, passes("[{\"range\":\"a\",\"cells\":[[0,0,0]]}]"));
    assertEquals(false, passes("[{\"range\":\"a\",\"start\":0}]"));
    assertEquals(false, passes("[{\"range\":\"a\",\"start\":0,\"cells\":[[0,0,0]],\"end\":0}]"));
    assertEquals(false, passes("[{\"range\":1,\"start\":0,\"cells\":[[0,0,0]]}]"));
    assertEquals(false, passes("[[]]"));
    assertEquals(false, passes("null"));
    assertEquals(false, passes("{}"));
  }

  @Test
  void aSequencePreviewCarriesOnlyItsDrawingAndOptionalExplanation() {
    String draft = "{\"session\":\"1\",\"overlay\":[]}";
    assertEquals(true, ToolOverlay.validSequencePreview(object(draft), "1"));
    assertEquals(false, ToolOverlay.validSequencePreview(object(draft), "2"));
    assertEquals(false, ToolOverlay.validSequencePreview(object(draft.replace("[]", "[{}]")), "1"));
    for (var field :
        java.util.List.of(
            "\"edit\":{}",
            "\"handles\":[]",
            "\"text\":null",
            "\"text\":\"\"",
            "\"text\":\"a\\nb\"",
            "\"text\":\"" + "a".repeat(201) + "\"")) {
      assertEquals(
          false,
          ToolOverlay.validSequencePreview(object(draft.replace("}", "," + field + "}")), "1"));
    }
    var explained = draft.replace("}", ",\"text\":\"" + "🟢".repeat(200) + "\"}");
    assertEquals(true, ToolOverlay.validSequencePreview(object(explained), "1"));
  }

  @Test
  void aMessageWithoutLinesOrWithoutHandlesPasses() {
    var bare = object("{\"handles\":[],\"overlay\":[]}");
    assertEquals(true, ToolLines.valid(bare));
    assertEquals(
        true,
        ToolOverlay.valid(
            Messages.sent("{\"id\":1,\"result\":{\"lines\":7}}".getBytes(StandardCharsets.UTF_8))
                .orElseThrow()));
  }

  private static JsonObject object(String text) {
    var read = CanonicalJson.readValue(text.getBytes(StandardCharsets.UTF_8));
    return (JsonObject) ((ReadResult.Accepted) read).value();
  }
}
