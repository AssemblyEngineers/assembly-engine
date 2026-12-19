package org.assemblyengine.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Optional;
import org.assemblyengine.engine.editor.EditorResult.Cell;
import org.assemblyengine.engine.editor.EditorResult.Role;
import org.junit.jupiter.api.Test;

/// Tests ordered maximal runs of precomposition cells.
class CellRunsTest {
  @Test
  void sortsAndJoinsOnlyAdjacentCellsWithTheSameActionAndBlock() {
    var dirt = Optional.of("minecraft:dirt");
    var air = Optional.of("minecraft:air");
    List<Cell> cells =
        List.of(
            new Cell(2, 0, 0, Role.CLEAR, air),
            new Cell(1, 0, 0, Role.WRITE, dirt),
            new Cell(0, 1, 0, Role.ADOPT, Optional.empty()),
            new Cell(0, 0, 0, Role.WRITE, dirt),
            new Cell(4, 0, 0, Role.CLEAR, air),
            new Cell(3, 0, 0, Role.CLEAR, air),
            new Cell(0, 1, 1, Role.ADOPT, Optional.empty()));

    assertEquals(
        List.of(
            new CellRuns.Run(0, 0, 0, 2, Role.WRITE, dirt),
            new CellRuns.Run(2, 0, 0, 3, Role.CLEAR, air),
            new CellRuns.Run(0, 1, 0, 1, Role.ADOPT, Optional.empty()),
            new CellRuns.Run(0, 1, 1, 1, Role.ADOPT, Optional.empty())),
        CellRuns.of(cells));
  }

  @Test
  void aRunSplitsWhereTheTakingElementChanges() {
    var stone = Optional.of("minecraft:stone");
    var by = (java.util.function.Function<String, Optional<String>>) Optional::ofNullable;
    List<Cell> cells =
        List.of(
            new Cell(0, 0, 0, Role.WRITE, stone, by.apply(null)),
            new Cell(1, 0, 0, Role.WRITE, stone, by.apply("door")),
            new Cell(2, 0, 0, Role.WRITE, stone, by.apply("door")),
            new Cell(3, 0, 0, Role.WRITE, stone, by.apply(null)));

    assertEquals(
        List.of(
            new CellRuns.Run(0, 0, 0, 1, Role.WRITE, stone, Optional.empty()),
            new CellRuns.Run(1, 0, 0, 2, Role.WRITE, stone, Optional.of("door")),
            new CellRuns.Run(3, 0, 0, 1, Role.WRITE, stone, Optional.empty())),
        CellRuns.of(cells));
  }

  @Test
  void doesNotWrapAtTheCoordinateLimit() {
    var block = Optional.of("minecraft:stone");
    var cells =
        List.of(
            new Cell(Long.MAX_VALUE, 0, 0, Role.WRITE, block),
            new Cell(Long.MIN_VALUE, 0, 0, Role.WRITE, block));

    assertEquals(2, CellRuns.of(cells).size());
    assertEquals(List.of(), CellRuns.of(List.of()));
  }
}
