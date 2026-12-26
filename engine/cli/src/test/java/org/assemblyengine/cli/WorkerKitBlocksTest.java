package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.authoring.OfferedSurvey;
import org.assemblyengine.authoring.api.Stopped;
import org.assemblyengine.authoring.api.SurveyDeclaration;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.serve.SurveyParams;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Checks what a survey's question about a kit block throws where it has no answer.
class WorkerKitBlocksTest {
  @TempDir Path site;

  @Test
  void asksNothingWithoutARegistryOrAState() throws Exception {
    TransportJobSite.install(site, WorkerListFixtures.Variant.ACCEPTANCE)
        .writeTrackSite("transport track {}\n");
    var capture = WorkerSolve.validate(WorkerListFixtures.checkpoint(site)).orElseThrow();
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
    var problem = new WorkerSurveyProblem(site, capture, survey, params, Set.of());

    assertThrows(NullPointerException.class, () -> problem.kitTakes(null));
    var stone = new BlockState("minecraft:stone", Map.of());
    assertThrows(IllegalStateException.class, () -> problem.kitTakes(stone));
  }
}
