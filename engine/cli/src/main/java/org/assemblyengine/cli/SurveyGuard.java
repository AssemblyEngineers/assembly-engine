package org.assemblyengine.cli;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.lsp.ToolProjection;
import org.assemblyengine.serve.SurveyParams;
import org.assemblyengine.serve.ToolBinding;

/// The original capture identifies the survey. Only its checked proposal and the files it touches
/// are tested against the current editor view.
record SurveyGuard(JsonObject proof, JsonObject acceptance) {
  private static final String FILE = "survey.json";
  private static final JsonInteger VERSION = new JsonInteger(1);

  /// Retain the identity of the admitted inputs without copying the snapshot into the job.
  static JsonObject capture(
      JobPaths jobs, WorkerCheckpoint checkpoint, SurveyParams params, ToolBinding binding) {
    var open = new LinkedHashMap<String, JsonValue>();
    ToolText.buffers(checkpoint.load().current())
        .forEach((path, buffer) ->
            open.put(
                path,
                new JsonObject(
                    Map.of(
                        "version",
                        buffer.version(),
                        "fingerprint",
                        digest(buffer.source().bytes())))));
    String assembly = Objects.requireNonNull(jobs.layout()).assembly() + "/assembly.ae";
    var sources = binding.sources();
    return new JsonObject(
        Map.of(
            "input",
            WorkerSurveys.jobInput(checkpoint, params),
            "checkpoint",
            new JsonString(Fingerprint.of(checkpoint.contents()).text()),
            "open",
            new JsonObject(open),
            "layout",
            layout(
                jobs,
                Objects.requireNonNull(sources.get("world.ae")).bytes(),
                Objects.requireNonNull(sources.get(assembly)).bytes())));
  }

  private static JsonString digest(byte[] bytes) {
    return new JsonString(Fingerprint.of(bytes).text());
  }

  /// The relocation table can change independently of either header.
  private static JsonObject layout(JobPaths jobs, byte[] world, byte[] assembly) {
    var layout = Objects.requireNonNull(jobs.layout());
    var paths = new LinkedHashMap<String, JsonValue>();
    layout.designPaths().forEach((local, visible) -> paths.put(local, new JsonString(visible)));
    return new JsonObject(
        Map.of(
            "format", new JsonInteger(2),
            "world", new JsonString(layout.world()),
            "assembly", new JsonString(layout.assembly()),
            "worldHeader", digest(world),
            "assemblyHeader", digest(assembly),
            "designPaths", new JsonObject(paths)));
  }

  /// A completed job survives worker replacement and can be checked by a separate process.
  static JsonString retain(
      StoreDirectory directory,
      JsonObject capture,
      JsonObject acceptance,
      JsonObject report,
      List<DesignOffer> designs)
      throws IOException {
    var after = new LinkedHashMap<String, JsonValue>();
    designs.forEach(design -> after.put(design.path(), digest(design.text().bytes())));
    var proof =
        new JsonObject(
            Map.of(
                "version",
                VERSION,
                "capture",
                capture,
                "acceptance",
                acceptance,
                "after",
                new JsonObject(after),
                "report",
                report));
    byte[] bytes = CanonicalJson.write(proof);
    WorkerResult.writeStaged(directory, Path.of(FILE), ByteBuffer.wrap(bytes));
    return digest(bytes);
  }

  /// Use only the validated job name and a pinned directory to locate the evidence.
  static SurveyGuard read(JobPaths jobs, String job) throws IOException {
    var bytes = SolveEvidence.artifact(jobs, job, List.of(FILE));
    if (!(CanonicalJson.read(bytes) instanceof ReadResult.Accepted accepted)
        || !(accepted.value() instanceof JsonObject proof)
        || !proof
            .members()
            .keySet()
            .equals(Set.of("version", "capture", "acceptance", "report", "after"))
        || !VERSION.equals(proof.members().get("version"))
        || !(proof.members().get("capture") instanceof JsonObject capture)
        || !capture.members().keySet().equals(Set.of("input", "layout", "open", "checkpoint"))
        || !(capture.members().get("checkpoint") instanceof JsonString)
        || !(capture.members().get("open") instanceof JsonObject)
        || !(capture.members().get("input") instanceof JsonObject input)
        || !Fingerprint.of(input).digits().equals(job)
        || !(proof.members().get("report") instanceof JsonObject)
        || !(proof.members().get("after") instanceof JsonObject)
        || !(proof.members().get("acceptance") instanceof JsonObject acceptance)
        || !SurveyOffer.offers(acceptance)) {
      throw new IllegalArgumentException("invalid survey evidence for job " + job);
    }
    return new SurveyGuard(proof, acceptance);
  }

  /// Both the disk layout and any open header must agree with the admitted assembly.
  boolean matchesLayout(JobPaths jobs, Map<String, ToolText.Current> open) throws IOException {
    String assembly = Objects.requireNonNull(jobs.layout()).assembly() + "/assembly.ae";
    byte[] worldBytes = Files.readAllBytes(jobs.root().resolve("world.ae"));
    byte[] assemblyBytes = Files.readAllBytes(jobs.root().resolve(assembly));
    var capture = (JsonObject) Objects.requireNonNull(proof.members().get("capture"));
    return layout(jobs, worldBytes, assemblyBytes).equals(capture.members().get("layout"))
        && matchesHeader(open, "world.ae", worldBytes)
        && matchesHeader(open, assembly, assemblyBytes);
  }

  private static boolean matchesHeader(
      Map<String, ToolText.Current> open, String path, byte[] bytes) {
    var buffer = open.get(path);
    return buffer == null || java.util.Arrays.equals(buffer.source().bytes(), bytes);
  }

  /// Replay only the checked splices and compare the bytes the proposal checker printed.
  private void verifyDesigns(JobPaths jobs, Map<String, ToolText.Current> open) throws IOException {
    var after = new LinkedHashMap<String, JsonValue>();
    for (var file : DesignOffer.Retained.read(acceptance)) {
      String source = "";
      if (file.fingerprint().isPresent()) {
        var buffer = open.get(file.path());
        byte[] bytes =
            buffer == null
                ? Files.readAllBytes(jobs.root().resolve(file.path()))
                : buffer.source().bytes();
        source = new String(bytes, StandardCharsets.UTF_8);
      }
      var text = ToolProjection.rewritten(source, (JsonArray) file.edits());
      after.put(file.path(), digest(text.getBytes(StandardCharsets.UTF_8)));
    }
    if (!new JsonObject(after).equals(proof.members().get("after"))) {
      throw new IllegalArgumentException("changed survey design");
    }
  }

  /// The exact result before the final condition includes the current versions of touched files.
  JsonObject seal(Map<String, JsonValue> result, List<JsonValue> changes) {
    result.put("edit", edit(changes));
    var fingerprint =
        Fingerprint.of(
            new JsonObject(
                Map.of(
                    "evidence", new JsonString(Fingerprint.of(proof).text()),
                    "result", new JsonObject(result))));
    var guarded = new ArrayList<>(changes);
    guarded.add(
        new JsonObject(
            Map.of(
                "kind",
                new JsonString("surveyGuard"),
                "version",
                VERSION,
                "job",
                Objects.requireNonNull(result.get("job")),
                "fingerprint",
                new JsonString(fingerprint.text()))));
    result.put("edit", edit(guarded));
    return new JsonObject(result);
  }

  private static JsonObject edit(List<JsonValue> changes) {
    return new JsonObject(Map.of("documentChanges", new JsonArray(changes)));
  }

  /// Recognize even a stripped condition or a mixed request before looking for solve evidence.
  static boolean requested(JobPaths jobs, List<JsonObject> offers) {
    for (var offer : offers) {
      if (offer.members().get("job") instanceof JsonString job
          && offer.members().get("files") instanceof JsonArray files
          && files.elements().contains(new JsonString(jobs.relative(job.value()) + FILE)))
        return true;
      if (offer.members().get("edit") instanceof JsonObject edit
          && edit.members().get("documentChanges") instanceof JsonArray changes
          && changes.elements().stream()
              .anyMatch(value ->
                  value instanceof JsonObject change
                      && (new JsonString("surveyGuard").equals(change.members().get("kind"))
                          || new JsonString("dataFile").equals(change.members().get("kind")))))
        return true;
    }
    return false;
  }

  /// Reconstruct the only eligible offer from retained facts, never from caller-supplied paths.
  static Fingerprint check(JobPaths jobs, SolveReviewRequest request) {
    if (request.offers().size() != 1)
      throw new IllegalArgumentException("expected one survey offer");
    var offer = request.offers().getFirst();
    try {
      String job = SolveGuard.id(offer);
      var guard = read(jobs, job);
      var result = new LinkedHashMap<String, JsonValue>();
      result.put("job", new JsonString(job));
      result.put("outcome", new JsonString("done"));
      result.put("files", WorkerResult.files(jobs, job, WorkerResult.Retention.LIVE));
      result.put("report", Objects.requireNonNull(guard.proof.members().get("report")));
      var expected =
          SurveyOffer.project(
              jobs,
              result,
              guard.acceptance,
              new WorkerResult.Documents(Optional.of(request.open()), Map.of(), List.of()),
              guard);
      if (!expected.equals(offer) || !(expected.members().get("edit") instanceof JsonObject edit)) {
        throw new IllegalArgumentException("changed survey offer for job " + job);
      }
      guard.verifyDesigns(jobs, request.open());
      return new Fingerprint(
          WorkerResult.text((JsonObject) SolveGuard.changes(edit).getLast(), "fingerprint"));
    } catch (IOException
        | IllegalArgumentException
        | IllegalStateException
        | ClassCastException
        | NullPointerException invalid) {
      throw new IllegalArgumentException("invalid or changed survey evidence or offer", invalid);
    }
  }
}
