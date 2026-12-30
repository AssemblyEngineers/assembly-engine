package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.authoring.OfferedSurvey;
import org.assemblyengine.authoring.api.Stopped;
import org.assemblyengine.authoring.api.SurveyDeclaration;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.serve.SurveyParams;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Checks what a survey's question about a kit block needs from the capture, and what it throws
/// where it has no answer.
class WorkerKitBlocksTest {
  private static final String REGISTRY =
      "9e2701fb3b24547c798fd99029c1c7bfe9cc41bef8a224144c86b735acc06d1a";

  @TempDir Path site;

  @Test
  void asksNothingWithoutARegistryOrAState() throws Exception {
    var problem = problem(EditorInputs.NONE);

    assertThrows(NullPointerException.class, () -> problem.kitTakes(null));
    var stone = new BlockState("minecraft:stone", Map.of());
    assertThrows(IllegalStateException.class, () -> problem.kitTakes(stone));
  }

  @Test
  void answersWithARegistryAndNoSnapshot() throws Exception {
    Path stored = Files.createDirectories(site.resolve(".ae/registry"));
    Files.copy(
        Path.of("..", "packs", "vanilla-1.20.1", "registry-1.20.1.json"),
        stored.resolve(REGISTRY + ".json"));
    var problem =
        problem(new EditorInputs(Optional.empty(), Optional.of(new DigestPrefix(REGISTRY))));

    assertThrows(IllegalStateException.class, () -> problem.world().block(0, 0, 0));
    assertTrue(problem.kitTakes(new BlockState("minecraft:stone", Map.of())));
    assertFalse(problem.kitTakes(new BlockState("minecraft:rail", Map.of())));
  }

  private WorkerSurveyProblem problem(EditorInputs inputs) throws Exception {
    TransportJobSite.install(site, WorkerListFixtures.Variant.ACCEPTANCE)
        .writeTrackSite("transport track {}\n");
    var capture = WorkerSolve.validate(WorkerListFixtures.checkpoint(site, inputs)).orElseThrow();
    var declaration =
        new SurveyDeclaration(
            new Name("copy"), List.of(), (_, _) -> new Stopped("nothing", List.of()));
    var survey =
        new OfferedSurvey("fixture.transport", declaration, EditorResult.Presentation.EMPTY);
    var params =
        new SurveyParams(
            "fixture.transport",
            "copy",
            List.of(),
            Map.of(),
            "design.ae",
            Optional.empty(),
            new JsonObject(Map.of()));

    return new WorkerSurveyProblem(
        JobPaths.captured(site, capture.binding()), capture, survey, params, Set.of());
  }
}
