package org.assemblyengine.cli;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.assemblyengine.authoring.api.DesignEdit;
import org.assemblyengine.authoring.api.Edit;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.editor.DesignChange;
import org.assemblyengine.engine.editor.DesignRewrite;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.lsp.ToolProjection;
import org.assemblyengine.serve.ToolBinding;

/// What a solution's design edits do to one design file: the guard on the captured text, the edits
/// a client applies to it and the text they give.
///
/// @param path the file, relative to the site
/// @param fingerprint the fingerprint of the captured text, or none for a file to create
/// @param edits the text edits, as the offer carries them
/// @param text the text with the edits applied
record DesignOffer(
    String path, Optional<String> fingerprint, JsonArray edits, EditorResult.Source text) {
  private static final String PATH = "path";
  private static final String FINGERPRINT = "fingerprint";
  private static final String EDITS = "edits";

  /// The member of a retained acceptance that lists the files.
  static final String ACCEPTANCE = "designFiles";

  /// Checks the design edits of a solution and gives the files they rewrite.
  ///
  /// @param component the solver's component
  /// @param solved the solved files the job proposes, which the edited site is judged with
  /// @param designEdits the design edits of the solution
  /// @param open the text of each document that was open when the solve started
  /// @throws IllegalArgumentException when the solution is refused, with why
  static List<DesignOffer> of(
      Path site,
      ToolBinding binding,
      WorkerProblem problem,
      String element,
      String component,
      List<DesignRewrite.SolvedFile> solved,
      List<DesignEdit> designEdits,
      Map<String, EditorResult.Source> open)
      throws IOException {
    if (designEdits.isEmpty()) return List.of();

    var facts = binding.facts();
    var target =
        facts.elements().stream()
            .filter(value -> value.name().equals(element))
            .findFirst()
            .orElseThrow();
    var request =
        new DesignRewrite.Request(
            binding.sources(),
            binding.metadata().orElseThrow(),
            facts.load().orElseThrow(),
            facts.authoring().orElseThrow(),
            facts.inputs().orElse(List.of()),
            new DesignRewrite.Origin.Solved(target, solved, problem.linkProposal()),
            problem.reach(component),
            designEdits.stream().map(edit -> change(edit, problem)).toList(),
            open);
    return switch (Engine.rewriteDesign(site, request)) {
      case DesignRewrite.Refused refusal -> throw refused(refusal.reason());
      case DesignRewrite.Written written -> {
        written.links().ifPresent(problem::checkedLinks);
        yield written.files().stream().map(DesignOffer::offer).toList();
      }
    };
  }

  private static IllegalArgumentException refused(String reason) {
    return new IllegalArgumentException("refused design edit, " + reason);
  }

  /// A solution's edit in the engine's terms. Only the worker knows whether the solver saved a
  /// digest that member edits change, so that reason travels with them to take its turn.
  private static DesignChange change(DesignEdit edit, WorkerProblem problem) {
    return switch (edit) {
      case DesignEdit.Members members ->
          new DesignChange.Members(
              values(members.edits()),
              problem.digestOutdated(members.edits())
                  ? "the solver saved digest(), which these edits change, and did not call"
                      + " digestWith with them"
                  : "");
      case DesignEdit.NewElement added -> added(added);
      case DesignEdit.GuardBox guard ->
          new DesignChange.Guard(
              guard.name().text(),
              WorkerProblem.boundBox(guard.box()),
              guard.file(),
              guard.allows().stream().map(Name::text).toList());
      case DesignEdit.RemoveGuard removed -> new DesignChange.RemoveGuard(removed.name().text());
    };
  }

  /// A new element, which a solve or a survey proposes, in the engine's terms.
  static DesignChange added(DesignEdit.NewElement added) {
    return new DesignChange.NewElement(
        added.component(),
        added.kind().text(),
        added.name().text(),
        values(added.members()),
        added.file());
  }

  private static Map<String, String> values(List<Edit> edits) {
    var values = new LinkedHashMap<String, String>();
    edits.forEach(edit -> values.put(edit.member().text(), edit.text()));
    return values;
  }

  /// Guards the captured text and places each replacement in it as a client counts positions.
  static DesignOffer offer(DesignRewrite.File file) {
    var before =
        new String(
            file.before().map(EditorResult.Source::bytes).orElse(new byte[0]),
            StandardCharsets.UTF_8);
    var edits =
        file.splices().stream()
            .<JsonValue>map(splice ->
                ToolProjection.textEdit(before, splice.start(), splice.end(), splice.text()))
            .toList();
    return new DesignOffer(
        file.path(),
        file.before().map(source -> Fingerprint.of(source.bytes()).text()),
        new JsonArray(edits),
        file.after());
  }

  /// The facts a request for the result needs, which outlive the worker that solved.
  JsonObject retained() {
    return new JsonObject(
        Map.of(
            PATH,
            new JsonString(path),
            FINGERPRINT,
            fingerprint.<JsonValue>map(JsonString::new).orElse(JsonNull.NULL),
            EDITS,
            edits));
  }

  /// One file of a retained acceptance.
  ///
  /// @param path the file, relative to the site
  /// @param fingerprint the fingerprint of the captured text, or none for a file to create
  /// @param edits the text edits
  record Retained(String path, Optional<String> fingerprint, JsonValue edits) {
    /// The files a retained acceptance lists, which are none for a solve with no design edits.
    static List<Retained> read(JsonObject acceptance) {
      if (!(acceptance.members().get(ACCEPTANCE) instanceof JsonArray files)) return List.of();
      var retained = new ArrayList<Retained>();
      for (JsonValue value : files.elements()) {
        var members = ((JsonObject) value).members();
        retained.add(
            new Retained(
                ((JsonString) Objects.requireNonNull(members.get(PATH))).value(),
                members.get(FINGERPRINT) instanceof JsonString held
                    ? Optional.of(held.value())
                    : Optional.empty(),
                Objects.requireNonNull(members.get(EDITS))));
      }
      return retained;
    }
  }
}
