package org.assemblyengine.build.reference;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class MarkdownTest {
  @Test
  void blockKindIsTheFirstNonblankStrippedBodyLine() {
    var block = new Markdown.Block(1, "mermaid", List.of("  ", "  C4Context  ", "flowchart LR"));

    assertEquals(Optional.of("C4Context"), block.kind());
  }

  @Test
  void blockWithoutANonblankBodyLineHasNoKind() {
    assertEquals(Optional.empty(), new Markdown.Block(1, "mermaid", List.of()).kind());
    assertEquals(
        Optional.empty(), new Markdown.Block(1, "mermaid", List.of("", "  ", "\t")).kind());
  }

  @Test
  void unknownFirstLineIsTheBlockKind() {
    var block = new Markdown.Block(1, "mermaid", List.of("flowchart LR", "C4Context"));

    assertEquals(Optional.of("flowchart LR"), block.kind());
  }

  @Test
  void textAfterAReportsTheLineOfTextRightAfterTheLastRowOfThatTableOnly() {
    var doc =
        new Markdown(
            "a.md", "| A |\n|---|\n| 1 |\n| 2 |\nSwallowed.\n\n| B |\n|---|\n| 3 |\n\nFree.\n");

    List<Markdown.Table> tables = doc.tables(doc.all());

    assertEquals(2, tables.size());
    assertEquals(Optional.of(new Markdown.Line(5, "Swallowed.")), doc.textAfter(tables.get(0)));
    assertEquals(Optional.empty(), doc.textAfter(tables.get(1)));
  }

  @Test
  void textAfterATableWithNoRowsIsTheLineAfterItsSeparator() {
    var doc = new Markdown("a.md", "| A |\n|---|\nSwallowed.\n");

    assertEquals(
        Optional.of(new Markdown.Line(3, "Swallowed.")),
        doc.textAfter(doc.tables(doc.all()).get(0)));
  }

  @Test
  void aHeadingAFenceABlankLineOrTheEndOfTheFileEndsATableWithoutText() {
    for (String after :
        List.of("\n", "## Next\n", "```text\n", "~~~\n", "````md\n", "  \n", "   ```text\n", "")) {
      var doc = new Markdown("a.md", "| A |\n|---|\n| 1 |\n" + after);

      assertEquals(Optional.empty(), doc.textAfter(doc.tables(doc.all()).get(0)), after);
    }
  }

  @Test
  void aLineOfSpacesOrAnIndentedFenceAfterATableIsNotText() {
    var spaces = new Markdown("a.md", "| A |\n|---|\n| 1 |\n   \nProse.\n");
    var indented =
        new Markdown("a.md", "- item\n\n  | A |\n  |---|\n  | 1 |\n  ```text\n  code\n  ```\n");

    assertEquals(Optional.empty(), spaces.textAfter(spaces.tables(spaces.all()).get(0)));
    assertEquals(Optional.empty(), indented.textAfter(indented.tables(indented.all()).get(0)));
  }

  @Test
  void aLineThatOnlyLooksLikeAFenceIsText() {
    var doc = new Markdown("a.md", "| A |\n|---|\n| 1 |\n```code``` is inline.\n");

    assertEquals(
        Optional.of(new Markdown.Line(4, "```code``` is inline.")),
        doc.textAfter(doc.tables(doc.all()).get(0)));
  }

  @Test
  void aTableInsideAFenceOfAnyKindIsNoTable() {
    for (String fence : List.of("```", "~~~", "````", "~~~~~")) {
      var doc = new Markdown("a.md", fence + "text\n| A |\n|---|\n| 1 |\nText.\n" + fence + "\n");

      assertEquals(List.of(), doc.tables(doc.all()), fence);
    }
  }

  @Test
  void aFenceEndsOnlyWithAtLeastAsManyOfTheSameCharacter() {
    var doc =
        new Markdown(
            "a.md",
            """
            ````md
            ```
            | A |
            |---|
            | 1 |
            Text.
            ```
            ~~~~
            | B |
            |---|
            ````

            | C |
            |---|
            | 3 |
            """);

    List<Markdown.Table> tables = doc.tables(doc.all());

    assertEquals(1, tables.size());
    assertEquals(List.of("C"), tables.get(0).header());
    List<Markdown.Block> blocks = doc.blocks(doc.all());
    assertEquals(1, blocks.size());
    assertEquals("md", blocks.get(0).info());
    assertEquals(1, blocks.get(0).line());
    assertEquals(9, blocks.get(0).body().size());
  }

  @Test
  void aFenceThatIsNeverClosedRunsToTheEndOfTheFile() {
    var doc = new Markdown("a.md", "```text\n| A |\n|---|\n| 1 |\n");

    assertEquals(List.of(), doc.tables(doc.all()));
    assertEquals(3, doc.blocks(doc.all()).get(0).body().size());
  }

  @Test
  void aTableIndentedAsCodeIsNoTableUnlessItBelongsToAListItem() {
    var code = new Markdown("a.md", "Prose.\n\n    | A |\n    |---|\n    | 1 |\n");
    var item = new Markdown("a.md", "1. Step\n\n       | A |\n       |---|\n       | 1 |\n");
    var nested = new Markdown("a.md", "- Step\n  text\n\n    | A |\n    |---|\n    | 1 |\n");
    var tab = new Markdown("a.md", "Prose.\n\n\t| A |\n\t|---|\n\t| 1 |\n");

    assertEquals(List.of(), code.tables(code.all()));
    assertEquals(1, item.tables(item.all()).size());
    assertEquals(1, nested.tables(nested.all()).size());
    assertEquals(List.of(), tab.tables(tab.all()));
  }

  @Test
  void aSeparatorRowInTheBodyOfATableIsFoundWhenItHasLongDashesOrNoSpaces() {
    var doc =
        new Markdown(
            "a.md",
            "| A | B |\n|---|---|\n| 1 | 2 |\n| C | D |\n|:---:|---|\n| 3 | 4 |\n| - | - |\n| -- | -- |\n|-|:-:|\n| 5 | 6 |\n| --- | :---: |\n");

    Markdown.Table table = doc.tables(doc.all()).get(0);

    assertEquals(
        List.of(5, 9, 11), doc.joinedSeparators(table).stream().map(Markdown.Row::line).toList());
  }

  @Test
  void aTableOfOneColumnHasNoJoinedSeparatorSinceADashRowIsAValueInIt() {
    var doc = new Markdown("a.md", "| A |\n|---|\n| --- |\n| 1 |\n|-|\n");

    assertEquals(List.of(), doc.joinedSeparators(doc.tables(doc.all()).get(0)));
  }

  @Test
  void twoTablesThatLostTheirBlankLineAreFoundWithSingleDashSeparatorsToo() {
    var doc = new Markdown("a.md", "| A | B |\n|-|-|\n| 1 | 2 |\n| C | D |\n|-|-|\n| 3 | 4 |\n");

    assertEquals(
        List.of(5),
        doc.joinedSeparators(doc.tables(doc.all()).get(0)).stream()
            .map(Markdown.Row::line)
            .toList());
  }

  @Test
  void aTableInABlockQuoteIsATableAndTheQuotedTextAfterItIsSwallowed() {
    var swallowed = new Markdown("a.md", "> | A |\n> |---|\n> | 1 |\n> Text.\n");
    var blank = new Markdown("a.md", "> | A |\n> |---|\n> | 1 |\n>\n> Text.\n");
    var lazy = new Markdown("a.md", "> | A |\n> |---|\n> | 1 |\nText.\n");
    var endedByBlank = new Markdown("a.md", "> | A |\n> |---|\n> | 1 |\n\nText.\n");
    var endedByHeading = new Markdown("a.md", "> | A |\n> |---|\n> | 1 |\n# Next\n");
    var endedByFence = new Markdown("a.md", "> | A |\n> |---|\n> | 1 |\n```text\n");
    var nested = new Markdown("a.md", "> > | A | B |\n> > |---|---|\n> > | 1 | 2 |\n> > Text.\n");
    var fenced = new Markdown("a.md", "> | A |\n> |---|\n> | 1 |\n> ```text\n");

    assertEquals(
        Optional.of(new Markdown.Line(4, "> Text.")),
        swallowed.textAfter(swallowed.tables(swallowed.all()).get(0)));
    assertEquals(Optional.empty(), blank.textAfter(blank.tables(blank.all()).get(0)));
    // A line with no quote marker continues the quote's paragraph, so the table swallows it too.
    assertEquals(
        Optional.of(new Markdown.Line(4, "Text.")), lazy.textAfter(lazy.tables(lazy.all()).get(0)));
    assertEquals(
        Optional.empty(), endedByBlank.textAfter(endedByBlank.tables(endedByBlank.all()).get(0)));
    assertEquals(
        Optional.empty(),
        endedByHeading.textAfter(endedByHeading.tables(endedByHeading.all()).get(0)));
    assertEquals(
        Optional.empty(), endedByFence.textAfter(endedByFence.tables(endedByFence.all()).get(0)));
    assertEquals(
        Optional.of(new Markdown.Line(4, "> > Text.")),
        nested.textAfter(nested.tables(nested.all()).get(0)));
    assertEquals(Optional.empty(), fenced.textAfter(fenced.tables(fenced.all()).get(0)));
    assertEquals(List.of("A"), swallowed.tables(swallowed.all()).get(0).header());
  }

  @Test
  void aFenceLineIndentedAsCodeOutsideAListIsNoFence() {
    var after = new Markdown("a.md", "| A |\n|---|\n| 1 |\n    ```text\n");
    var before = new Markdown("a.md", "Prose.\n\n    ```text\n\n| A |\n|---|\n| 1 |\nText.\n");
    var inList = new Markdown("a.md", "- item\n\n      ```text\n      code\n      ```\n");

    assertEquals(
        Optional.of(new Markdown.Line(4, "    ```text")),
        after.textAfter(after.tables(after.all()).get(0)));
    assertEquals(1, before.tables(before.all()).size());
    assertEquals(
        Optional.of(new Markdown.Line(8, "Text.")),
        before.textAfter(before.tables(before.all()).get(0)));
    assertEquals(List.of(), before.blocks(before.all()));
    assertEquals(1, inList.blocks(inList.all()).size());
  }
}
