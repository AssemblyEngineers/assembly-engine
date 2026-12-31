package org.assemblyengine.cli;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.authoring.api.DataFile;
import org.assemblyengine.authoring.api.SurveyProposal;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.editor.EditorResult;
import org.jspecify.annotations.Nullable;

/// What a survey's proposal leaves in its job's directory, and what it offers: the new data files,
/// staged there, and the design files that its new elements rewrite.
final class SurveyOffer {
  /// The member of a retained acceptance that lists the data files, which only a survey's has.
  private static final String ACCEPTANCE = "dataFiles";

  private static final String PATH = "path";
  private static final String FILE = "file";
  private static final String FINGERPRINT = "fingerprint";

  private SurveyOffer() {}

  /// Whether the facts a job retained are those of a survey.
  static boolean offers(JsonObject acceptance) {
    return acceptance.members().containsKey(ACCEPTANCE);
  }

  /// Checks a proposal, so that a refused one stages nothing, then stages its data files and gives
  /// the facts that acceptance needs. A staged file is numbered in the order of the paths, which
  /// keeps the folders of the paths out of the job's directory.
  ///
  /// @param open the text of each document that was open when the survey started
  /// @throws IllegalArgumentException when the proposal is refused or a file cannot be staged, with
  ///   why, which fails the job and not its worker as it does for a solve
  static JsonObject stage(
      JobPaths jobs,
      String job,
      WorkerSurveys.Admission.Ready ready,
      SurveyProposal proposal,
      Map<String, EditorResult.Source> open,
      JsonObject report)
      throws IOException {
    var checked =
        WorkerSurveys.check(jobs, ready, proposal, open).stream().map(DesignOffer::offer).toList();
    var designs = checked.stream().<JsonValue>map(DesignOffer::retained).toList();
    var files =
        proposal.files().stream()
            .sorted(Comparator.comparing(DataFile::path, CodePointOrder.INSTANCE))
            .toList();

    var staged = new ArrayList<JsonValue>();
    var accepted = new LinkedHashMap<String, JsonValue>();
    String staging = job;
    try (var directory = CompanionDirectory.openJob(jobs, Path.of(job))) {
      for (int index = 0; index < files.size(); index++) {
        String path = files.get(index).path();
        ByteBuffer data = files.get(index).data();
        var bytes = new byte[data.remaining()];
        data.get(bytes);
        String name = stagedName(index, path);
        staging = name;
        WorkerResult.writeStaged(directory, Path.of(name), ByteBuffer.wrap(bytes));
        staged.add(
            new JsonObject(
                Map.of(
                    PATH,
                    new JsonString(path),
                    FILE,
                    new JsonString(jobs.relative(job) + name),
                    FINGERPRINT,
                    new JsonString(Fingerprint.of(bytes).text()))));
      }
      accepted.put(ACCEPTANCE, new JsonArray(staged));
      accepted.put(DesignOffer.ACCEPTANCE, new JsonArray(designs));
      var layout = jobs.layout();
      if (layout != null) {
        accepted.put("world", new JsonString(layout.world()));
        accepted.put("assembly", new JsonString(layout.assembly()));
        staging = "survey.json";
        var proof =
            SurveyGuard.retain(
                directory, ready.evidence(), new JsonObject(accepted), report, checked);
        accepted.put("surveyProof", proof);
      }
    } catch (IOException failed) {
      throw new IllegalArgumentException("cannot stage " + staging, failed);
    }

    return new JsonObject(accepted);
  }

  /// The offer of a completed survey at one result request, or its refusal: `syntax` for any design
  /// file of the offer before `content_modified` for any file.
  static JsonObject response(
      Path site, Map<String, JsonValue> result, JsonObject acceptance, WorkerResult.Request request)
      throws IOException {
    var documents = WorkerResult.Documents.at(request);
    if (!acceptance.members().containsKey("world")
        && !Files.exists(site.resolve("world.ae"), LinkOption.NOFOLLOW_LINKS)) {
      return project(JobPaths.original(site), result, acceptance, documents, null);
    }
    try {
      var jobs = JobPaths.world(WorldLayout.open(site));
      var guard = SurveyGuard.read(jobs, WorkerResult.text(new JsonObject(result), "job"));
      var retained = new LinkedHashMap<>(acceptance.members());
      var proof = retained.remove("surveyProof");
      if (!new JsonString(Fingerprint.of(guard.proof()).text()).equals(proof)
          || !guard.acceptance().equals(new JsonObject(retained))
          || !Objects.equals(guard.proof().members().get("report"), result.get("report"))) {
        return WorkerResult.refused(result, "content_modified");
      }
      return project(jobs, result, guard.acceptance(), documents, guard);
    } catch (IOException | IllegalArgumentException invalid) {
      return WorkerResult.refused(result, "content_modified");
    }
  }

  /// Both the worker and the read-only check project the same retained changes.
  static JsonObject project(
      JobPaths jobs,
      Map<String, JsonValue> result,
      JsonObject acceptance,
      WorkerResult.Documents documents,
      @Nullable SurveyGuard guard)
      throws IOException {
    Path site = jobs.root();
    if ((jobs.layout() != null) != (guard != null)) {
      return WorkerResult.refused(result, "content_modified");
    }
    Set<String> paths = documents.open().map(Map::keySet).orElse(Set.of());
    if (guard != null
        && (!matches(jobs, acceptance, paths)
            || !guard.matchesLayout(jobs, documents.open().orElse(Map.of())))) {
      return WorkerResult.refused(result, "content_modified");
    }
    if (DesignOffer.Retained.read(acceptance).stream()
        .anyMatch(design -> documents.syntax().contains(design.path()))) {
      return WorkerResult.refused(result, "syntax");
    }

    var designs = WorkerResult.designFiles(site, acceptance, documents);
    var data =
        dataFiles(jobs, acceptance, paths, (JsonString) Objects.requireNonNull(result.get("job")));
    if (designs.isEmpty() || data.isEmpty()) {
      return WorkerResult.refused(result, "content_modified");
    }

    var changes = new ArrayList<JsonValue>(data.orElseThrow());
    changes.addAll(designs.orElseThrow());
    if (guard != null) {
      if (changes.isEmpty()) return WorkerResult.refused(result, "content_modified");
      return guard.seal(result, changes);
    }
    result.put("edit", new JsonObject(Map.of("documentChanges", new JsonArray(changes))));
    return new JsonObject(result);
  }

  /// Only the original assembly and ordinary visible design files may receive retained edits.
  private static boolean matches(JobPaths jobs, JsonObject acceptance, Set<String> open)
      throws IOException {
    var layout = Objects.requireNonNull(jobs.layout());
    if (!new JsonString(layout.world()).equals(acceptance.members().get("world"))
        || !new JsonString(layout.assembly()).equals(acceptance.members().get("assembly"))) {
      return false;
    }
    var designs = DesignOffer.Retained.read(acceptance);
    var captured = new LinkedHashSet<String>();
    var targets = new LinkedHashSet<String>();
    for (var design : designs) {
      if (!targets.add(design.path())) return false;
      if (design.fingerprint().isPresent()) captured.add(design.path());
    }
    // A new path must leave room for every other target and every open document.
    for (var design : designs) {
      var others = new LinkedHashSet<>(targets);
      others.remove(design.path());
      others.addAll(open);
      if (!Engine.refusedDesignFile(layout, captured, others, design.path()).isEmpty()) {
        return false;
      }
    }
    return true;
  }

  private static String stagedName(int index, String path) {
    return index + "-" + path.substring(path.lastIndexOf('/') + 1);
  }

  /// The `dataFile` entries of an offer, or empty when one of the files can no longer be created.
  private static Optional<List<JsonValue>> dataFiles(
      JobPaths jobs, JsonObject acceptance, Set<String> open, JsonString job) throws IOException {
    var entries = new ArrayList<JsonValue>();
    var files = (JsonArray) Objects.requireNonNull(acceptance.members().get(ACCEPTANCE));
    var local = new LinkedHashSet<>(jobs.localDocuments(open));
    for (JsonValue value : files.elements()) {
      var file = (JsonObject) value;
      String path = WorkerResult.text(file, PATH);
      String source = WorkerResult.text(file, FILE);
      String name = stagedName(entries.size(), path);
      if (!source.equals(jobs.relative(job.value()) + name)
          || !Engine.refusedDataFile(jobs.assembly(), local, path).isEmpty())
        return Optional.empty();
      if (jobs.layout() != null) {
        var bytes = SolveEvidence.artifact(jobs, job.value(), List.of(name));
        if (!Fingerprint.of(bytes).text().equals(WorkerResult.text(file, FINGERPRINT))) {
          return Optional.empty();
        }
      }
      local.add("data/" + path);
      entries.add(
          new JsonObject(
              Map.of(
                  "kind",
                  new JsonString("dataFile"),
                  "oldUri",
                  WorkerResult.fileUri(jobs.root().resolve(source)),
                  "newUri",
                  WorkerResult.fileUri(jobs.assembly().resolve("data/" + path)),
                  FINGERPRINT,
                  new JsonString(WorkerResult.text(file, FINGERPRINT)))));
    }
    return Optional.of(entries);
  }
}
