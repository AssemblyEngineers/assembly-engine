package org.assemblyengine.cli;

import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import org.assemblyengine.authoring.Catalog;
import org.assemblyengine.authoring.OfferedSurvey;
import org.assemblyengine.authoring.SurveySettings;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.serve.SurveyParams;
import org.assemblyengine.serve.ToolBinding;

/// What a survey's start does before it is a job: the refusals that need the capture and the
/// catalog, in their order, and the name of the job.
final class WorkerSurveys {
  private WorkerSurveys() {}

  /// A survey ready to run, or why it may not.
  sealed interface Admission {
    /// Everything the job runs with.
    record Ready(
        Catalog catalog, OfferedSurvey survey, ToolBinding binding, WorkerSurveyProblem problem)
        implements Admission {}

    /// The response that refuses the start.
    record Refused(int code, String message, Map<String, JsonValue> data) implements Admission {}
  }

  /// Judges a start whose parameters have their shape and whose snapshot is the retained one.
  static Admission admit(
      Path site, WorkerTools tools, WorkerCheckpoint checkpoint, SurveyParams params)
      throws IOException {
    var validated = WorkerSolve.validate(checkpoint.contents());
    if (validated.isEmpty()) {
      return new Admission.Refused(WorkerJobs.CONTENT_MODIFIED, "Content modified", Map.of());
    }
    var load = checkpoint.load();
    var capture = validated.orElseThrow();
    var catalog =
        tools.registrationUnavailable(load)
            ? java.util.Optional.<Catalog>empty()
            : WorkerSolve.loadCatalog(capture).catalog();
    var offered =
        catalog
            .flatMap(value -> value.survey(params.component(), new Name(params.survey())))
            .filter(_ -> load.uses().contains(params.component()));
    if (offered.isEmpty()) return invalid("Unknown survey", "survey", params.survey());
    var survey = offered.orElseThrow();
    var setting = SurveySettings.refused(survey, params.settings());
    if (setting.isPresent()) return invalid("Invalid setting", "setting", setting.orElseThrow());
    var binding = capture.binding();
    var refused =
        Engine.refusedDesignFile(
            site,
            binding.metadata().orElseThrow().libraries().keySet(),
            binding.sources().keySet(),
            params.path());
    if (!refused.isEmpty()) return invalid("Invalid path", "path", params.path());

    var open = ToolText.texts(load.current()).keySet();
    var problem = new WorkerSurveyProblem(site, capture, survey, params, open);
    return new Admission.Ready(catalog.orElseThrow(), survey, binding, problem);
  }

  private static Admission invalid(String message, String member, String value) {
    return new Admission.Refused(
        WorkerJobs.INVALID_PARAMS, message, Map.of(member, new JsonString(value)));
  }

  /// The parameters as written, with the snapshot and the session's number, name the job: a second
  /// start of a running survey joins it, and a different request is a different job.
  static String jobId(WorkerCheckpoint checkpoint, SurveyParams params) {
    var named = new LinkedHashMap<>(params.written().members());
    named.put("snapshot", new JsonString(checkpoint.snapshot()));
    named.put("serve", new JsonInteger(checkpoint.load().serve()));
    return Fingerprint.of(new JsonObject(named)).digits();
  }
}
