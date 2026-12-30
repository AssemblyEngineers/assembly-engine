package org.assemblyengine.cli;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.authoring.Catalog;
import org.assemblyengine.authoring.OfferedSurvey;
import org.assemblyengine.authoring.SurveySettings;
import org.assemblyengine.authoring.api.DataFile;
import org.assemblyengine.authoring.api.SurveyProposal;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.solve.DesignRewrite;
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
    ///
    /// @param reach the components whose kinds a new element may have
    record Ready(
        Catalog catalog,
        OfferedSurvey survey,
        ToolBinding binding,
        WorkerSurveyProblem problem,
        String file,
        Set<String> reach,
        JsonObject evidence)
        implements Admission {}

    /// The response that refuses the start.
    record Refused(int code, String message, Map<String, JsonValue> data) implements Admission {}
  }

  /// Judges a start whose parameters have their shape and whose snapshot is the retained one.
  static Admission admit(
      JobPaths jobs, WorkerTools tools, WorkerCheckpoint checkpoint, SurveyParams params)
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
    try {
      if (!jobs.captures(binding)) {
        return new Admission.Refused(WorkerJobs.CONTENT_MODIFIED, "Content modified", Map.of());
      }
      var refused = jobs.refusedDesign(binding, params.path());
      if (!refused.isEmpty()) return invalid("Invalid path", "path", params.path());
    } catch (WorldView.Invalid changed) {
      return new Admission.Refused(
          WorkerJobs.CONTENT_MODIFIED,
          "Content modified",
          Map.of("path", new JsonString(changed.path())));
    }

    var open = ToolText.texts(load.current()).keySet();
    var problem = new WorkerSurveyProblem(jobs, capture, survey, params, open);
    var reach = WorkerProblem.reach(capture.inputs().parts(), survey.component());
    var evidence =
        jobs.layout() == null
            ? new JsonObject(Map.of())
            : SurveyGuard.capture(jobs, checkpoint, params, binding);
    return new Admission.Ready(
        catalog.orElseThrow(), survey, binding, problem, params.path(), reach, evidence);
  }

  /// Checks what a survey proposed against the capture it started from, and gives the design files
  /// that its new elements rewrite.
  ///
  /// @param open the text of each document that was open when the survey started
  /// @throws IllegalArgumentException when the proposal is refused, with why
  static List<DesignRewrite.File> check(
      JobPaths jobs,
      Admission.Ready ready,
      SurveyProposal proposal,
      Map<String, EditorResult.Source> open)
      throws IOException {
    var binding = ready.binding();
    try {
      if (!jobs.captures(binding)) throw new IllegalArgumentException("The survey scope changed.");
    } catch (WorldView.Invalid changed) {
      throw new IllegalArgumentException("The survey scope changed at " + changed.path(), changed);
    }
    var facts = binding.facts();
    var request =
        new DesignRewrite.Request(
            binding.sources(),
            binding.metadata().orElseThrow(),
            facts.load().orElseThrow(),
            facts.authoring().orElseThrow(),
            facts.inputs().orElse(List.of()),
            new DesignRewrite.Origin.Surveyed(
                ready.file(), proposal.files().stream().map(WorkerSurveys::data).toList()),
            ready.reach(),
            proposal.elements().stream().map(DesignOffer::added).toList(),
            open);
    return switch (Engine.rewriteDesign(jobs.root(), request)) {
      case DesignRewrite.Refused refusal ->
          throw new IllegalArgumentException("refused proposal, " + refusal.reason());
      case DesignRewrite.Written written -> written.files();
    };
  }

  /// A proposed file in the engine's terms.
  private static DesignRewrite.DataFile data(DataFile file) {
    var data = file.data();
    var bytes = new byte[data.remaining()];
    data.get(bytes);
    return new DesignRewrite.DataFile(file.path(), new EditorResult.Source(bytes));
  }

  private static Admission invalid(String message, String member, String value) {
    return new Admission.Refused(
        WorkerJobs.INVALID_PARAMS, message, Map.of(member, new JsonString(value)));
  }

  /// The parameters as written, with the snapshot and the session's number, name the job: a second
  /// start of a running survey joins it, and a different request is a different job.
  static String jobId(WorkerCheckpoint checkpoint, SurveyParams params) {
    return Fingerprint.of(jobInput(checkpoint, params)).digits();
  }

  /// The same canonical input identifies the retained proof and the running job.
  static JsonObject jobInput(WorkerCheckpoint checkpoint, SurveyParams params) {
    var named = new LinkedHashMap<>(params.written().members());
    named.put("snapshot", new JsonString(checkpoint.snapshot()));
    named.put("serve", new JsonInteger(checkpoint.load().serve()));
    return new JsonObject(named);
  }
}
