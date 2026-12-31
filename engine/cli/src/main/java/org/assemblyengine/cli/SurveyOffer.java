package org.assemblyengine.cli;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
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
import org.assemblyengine.engine.editor.EditorResult;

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
  /// @param file the design file for a new element that names none
  /// @param open the text of each document that was open when the survey started
  /// @throws IllegalArgumentException when the proposal is refused or a file cannot be staged, with
  ///   why, which fails the job and not its worker as it does for a solve
  static JsonObject stage(
      JobPaths jobs,
      String job,
      WorkerSurveys.Admission.Ready ready,
      String file,
      SurveyProposal proposal,
      Map<String, EditorResult.Source> open)
      throws IOException {
    var designs =
        WorkerSurveys.check(jobs.root(), ready, file, proposal, open).stream()
            .map(DesignOffer::offer)
            .<JsonValue>map(DesignOffer::retained)
            .toList();
    var files =
        proposal.files().stream()
            .sorted(Comparator.comparing(DataFile::path, CodePointOrder.INSTANCE))
            .toList();

    var staged = new ArrayList<JsonValue>();
    String staging = job;
    try (var directory = CompanionDirectory.openJob(jobs, Path.of(job))) {
      for (int index = 0; index < files.size(); index++) {
        String path = files.get(index).path();
        ByteBuffer data = files.get(index).data();
        var bytes = new byte[data.remaining()];
        data.get(bytes);
        String name = index + "-" + path.substring(path.lastIndexOf('/') + 1);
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
    } catch (IOException failed) {
      throw new IllegalArgumentException("cannot stage " + staging, failed);
    }

    var accepted = new LinkedHashMap<String, JsonValue>();
    accepted.put(ACCEPTANCE, new JsonArray(staged));
    accepted.put(DesignOffer.ACCEPTANCE, new JsonArray(designs));
    return new JsonObject(accepted);
  }

  /// The offer of a completed survey at one result request, or its refusal: `syntax` for any design
  /// file of the offer before `content_modified` for any file.
  static JsonObject response(
      Path site, Map<String, JsonValue> result, JsonObject acceptance, WorkerResult.Request request)
      throws IOException {
    var load = request.retained().load();
    var syntax = load.map(held -> held.current().syntax()).orElse(List.of());
    if (DesignOffer.Retained.read(acceptance).stream()
        .anyMatch(design -> syntax.contains(design.path()))) {
      return WorkerResult.refused(result, "syntax");
    }

    var designs = WorkerResult.designFiles(site, acceptance, request);
    Set<String> open = load.map(held -> ToolText.texts(held.current()).keySet()).orElse(Set.of());
    var data = dataFiles(site, acceptance, open);
    if (designs.isEmpty() || data.isEmpty()) {
      return WorkerResult.refused(result, "content_modified");
    }

    var changes = new ArrayList<JsonValue>(data.orElseThrow());
    changes.addAll(designs.orElseThrow());
    result.put("edit", new JsonObject(Map.of("documentChanges", new JsonArray(changes))));
    return new JsonObject(result);
  }

  /// The `dataFile` entries of an offer, or empty when one of the files can no longer be created.
  private static Optional<List<JsonValue>> dataFiles(
      Path site, JsonObject acceptance, Set<String> open) throws IOException {
    var entries = new ArrayList<JsonValue>();
    var files = (JsonArray) Objects.requireNonNull(acceptance.members().get(ACCEPTANCE));
    for (JsonValue value : files.elements()) {
      var file = (JsonObject) value;
      String path = WorkerResult.text(file, PATH);
      String source = WorkerResult.text(file, FILE);
      var jobs =
          source.startsWith(".ae-world/jobs/")
              ? JobPaths.world(org.assemblyengine.engine.WorldLayout.open(site))
              : JobPaths.original(site);
      if (!Engine.refusedDataFile(jobs.assembly(), jobs.localDocuments(open), path).isEmpty())
        return Optional.empty();
      entries.add(
          new JsonObject(
              Map.of(
                  "kind",
                  new JsonString("dataFile"),
                  "oldUri",
                  WorkerResult.fileUri(site.resolve(source)),
                  "newUri",
                  WorkerResult.fileUri(jobs.assembly().resolve("data/" + path)),
                  FINGERPRINT,
                  new JsonString(WorkerResult.text(file, FINGERPRINT)))));
    }
    return Optional.of(entries);
  }
}
