package org.assemblyengine.engine.language;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult;
import org.junit.jupiter.api.Test;

/// What the printer may write for a proposal is what the syntax stage reads back. A list of records
/// whose field is itself a list of records is the one declared type that can hold any depth.
class DesignPrinterNestingTest {
  private static final EditorResult.Kind KIND =
      new EditorResult.Kind(
          "demo.nesting",
          "rooms",
          Map.of("inside", Kinds.Type.RECORDS.name()),
          List.of(),
          List.of(),
          Optional.empty(),
          Set.of(),
          Map.of(),
          Map.of(
              "inside",
              List.of(new EditorResult.Field("next", Kinds.Type.RECORDS.name(), true, List.of()))),
          Optional.empty(),
          Map.of(),
          EditorResult.Presentation.EMPTY);

  @Test
  void aValueAtTheLimitIsPrintedAndReadBack() {
    // A list and a record make two levels, so 32 pairs are 64.
    String value = "[{ next = ".repeat(31) + "[{}]" + " }]".repeat(31);

    Map<String, String> printed = print(value).orElseThrow();

    String block = "rooms one {\n" + printed.get("inside") + "}\n";
    assertInstanceOf(
        Outcome.Done.class, SourceReader.read("rooms.ae", block.getBytes(StandardCharsets.UTF_8)));
    assertEquals(64, block.chars().filter(c -> c == '[' || c == '{').count() - 1);
  }

  @Test
  void aValueOneLevelDeeperIsNotPrinted() {
    String value = "[{ next = ".repeat(31) + "[{ next = [] }]" + " }]".repeat(31);

    assertTrue(print(value).isEmpty());
  }

  /// Printing alone does not show the limit of an edit, since what is too deep to read back is
  /// dropped whatever the limit of an edit is.
  @Test
  void anEditRefusesTheLevelAfterTheLimitWhetherItIsAListOrARecord() {
    String refused = "a value nests more than 64 levels";

    assertEquals("", DesignPrinter.beyondLimits("[".repeat(64) + "]".repeat(64)));
    assertEquals(refused, DesignPrinter.beyondLimits("[".repeat(65) + "]".repeat(65)));
    assertEquals("", DesignPrinter.beyondLimits("{ a = ".repeat(64) + "}".repeat(64)));
    assertEquals(refused, DesignPrinter.beyondLimits("{ a = ".repeat(65) + "}".repeat(65)));
    // Both kinds count toward the one limit.
    assertEquals(
        refused, DesignPrinter.beyondLimits("[{ a = ".repeat(32) + "[]" + " }]".repeat(32)));
  }

  private static Optional<Map<String, String>> print(String value) {
    return DesignPrinter.digestTexts(
        "rooms.ae",
        "rooms one {}\n".getBytes(StandardCharsets.UTF_8),
        new Place.Position("rooms.ae", 1, 1),
        KIND,
        Map.of("inside", value),
        List.of(),
        Map.of(),
        Map.of());
  }
}
