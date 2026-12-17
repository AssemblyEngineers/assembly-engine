package org.assemblyengine.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.plan.PresentedSite;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Lowers a locked component that declares every presentation fact, so the fallback reads of its
/// real jar are shown: an unset member lowers as the default the kind declares, and a written one
/// as written.
class PresentationLoweringTest {
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"));

  @TempDir Path site;

  private List<String> cellsOf(EditorResult compiled, String element) {
    return compiled.bound().orElseThrow().elements().stream()
        .filter(candidate -> candidate.name().equals(element))
        .findFirst()
        .orElseThrow()
        .cells()
        .orElseThrow()
        .stream()
        .map(cell -> cell.x() + "," + cell.y() + "," + cell.z() + " " + cell.block().orElseThrow())
        .toList();
  }

  @Test
  void anUnsetScalarLowersAsItsDeclaredDefaultAndAWrittenOneAsWritten() throws IOException {
    PresentedSite.install(site, FIXTURES);

    EditorResult compiled = new Engine(site).compileForEditor(PresentedSite.STORED, Map.of());
    // The site's stones float, so the compile reports them; the cells are what is pinned.
    // The row origin is x=0 and y=0. The unset element adds 3 (height), 1 (floor of 3/2), 1 (the
    // index of `hold`), 1 (rise), 2 (floor of 5/2) and 1 (the index of `open`).
    assertEquals(List.of("0,9,0 minecraft:stone"), cellsOf(compiled, "unset"));
    // The written element starts at x=1 and adds 12, 2, 0 (the index of `change`), 0, 1 and 0.
    assertEquals(List.of("1,15,0 minecraft:stone"), cellsOf(compiled, "written"));
  }
}
