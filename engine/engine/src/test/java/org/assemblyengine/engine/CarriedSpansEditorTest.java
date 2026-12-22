package org.assemblyengine.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.FindingCells;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.engine.editor.EditorResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// An editor compile of a site with a span nothing carries gives the finding and its cells, so an
/// editor can show the stretch.
class CarriedSpansEditorTest {
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"));
  private static final EditorInputs STORED =
      new EditorInputs(
          Optional.of(new DigestPrefix("bda5")), Optional.of(new DigestPrefix("505d")));

  @TempDir Path site;

  private static void copy(Path from, Path to) throws IOException {
    try (Stream<Path> paths = Files.walk(from)) {
      for (Path path : paths.toList()) {
        Path target = to.resolve(from.relativize(path).toString());
        if (Files.isDirectory(path)) {
          Files.createDirectories(target);
        } else {
          Files.copy(path, target, StandardCopyOption.REPLACE_EXISTING);
        }
      }
    }
  }

  @Test
  void theFindingOfAnUncarriedSpanHasItsCells() throws Exception {
    copy(FIXTURES.resolve("conditions/base/site"), site);
    copy(FIXTURES.resolve("plan/span-uncarried/site"), site);

    EditorResult compiled = new Engine(site).compileForEditor(STORED, Map.of());

    List<Finding> uncarried =
        compiled.findings().stream()
            .map(EditorResult.Diagnostic::finding)
            .filter(finding -> finding.code() == Code.PHYSICAL_UNCARRIED_SPAN)
            .toList();
    assertEquals(
        List.of("No element carries this span of deck: the middle"),
        uncarried.stream().map(Finding::message).toList());
    FindingCells cells = uncarried.getFirst().cells();
    assertEquals(8, cells.listed().size());
    assertEquals(0, cells.omitted());
    assertEquals(new FindingCells.Cell(4, 0, 4), cells.listed().getFirst());
    assertEquals(new FindingCells.Cell(7, 0, 5), cells.listed().getLast());
  }
}
