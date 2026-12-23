package org.assemblyengine.cli;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import org.assemblyengine.authoring.JobEnd;
import org.assemblyengine.authoring.SolveJob;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.serve.Delivery;

/// Runs one captured standalone job in a child process.
final class StandaloneWorker {
  private StandaloneWorker() {}

  /// Reads the captured request, then runs only after the owner registers the job.
  static int run(InputStream input, OutputStream output, WorkerLog log) throws IOException {
    var reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8));
    var request = read(reader);
    var checkpoint = (JsonObject) Objects.requireNonNull(request.members().get("checkpoint"));
    Path site = Path.of(".").toAbsolutePath().normalize();
    if (request.members().containsKey("list")) return list(output, checkpoint);
    boolean stale = request.members().containsKey("stale");
    var earlier = new Earlier(staged(site, request), designs(request));
    String component = text(request, "component");
    String element = text(request, "element");
    var selection =
        WorkerSolve.select(
            checkpoint,
            overlay(site, request),
            component,
            new Name(text(request, "solver")),
            element);
    if (selection instanceof WorkerSolve.Selection.Refused refused) {
      send(output, Map.of("refused", new JsonString(refused.cause().text())));
      return 0;
    }
    var selected = ((WorkerSolve.Selection.Ready) selection).solve();
    send(output, Map.of("ready", new JsonString(selected.binding().id())));
    String job = text(read(reader), "job");
    Path directory = site.resolve(".ae/jobs").resolve(job);
    Files.createDirectory(directory);
    if (stale) send(output, Map.of("directory", new JsonString(job)));

    var solve = new SolveJob(selected.catalog(), (done, total) -> progress(output, done, total));
    Thread.ofPlatform().daemon().start(() -> cancel(reader, solve));
    var end = solve(site, directory, log, selected, element, earlier.store(), solve);
    if (end instanceof JobEnd.Ended) {
      send(output, Map.of("cancelled", JsonNull.NULL));
      return 0;
    }
    Reported reported;
    try {
      reported = result(site, job, checkpoint, selected, element, end, earlier);
    } catch (IllegalArgumentException invalid) {
      String summary = invalid.getClass().getName() + ": " + invalid.getMessage();
      var failed = new JobEnd.Failed(summary);
      reported = result(site, job, checkpoint, selected, element, failed, earlier);
    }
    var result = reported.result();
    // A run that solves every pending element saves its successful results together at the end.
    if (!stale || !new JsonString("done").equals(result.members().get("outcome"))) {
      retain(directory, result);
    }
    var message = new LinkedHashMap<String, JsonValue>();
    message.put("result", result);
    // The jobs that follow in the run capture the design with this job's edits applied.
    if (stale && !reported.edited().isEmpty()) {
      message.put("design", new JsonObject(reported.edited()));
    }
    send(output, message);
    return 0;
  }

  /// What the earlier jobs of a run stand in place of: store files and design texts.
  private record Earlier(Map<String, byte[]> store, Map<String, ToolText.Current> designs) {}

  /// A job's result with the text of each design file its offer edits.
  private record Reported(JsonObject result, Map<String, JsonValue> edited) {}

  /// Runs the selected solver with its declared outputs and the registered job's log.
  private static JobEnd solve(
      Path site,
      Path directory,
      WorkerLog log,
      WorkerSolve selected,
      String element,
      Map<String, byte[]> staged,
      SolveJob solve)
      throws IOException {
    var target =
        selected.binding().facts().elements().stream()
            .filter(value -> value.name().equals(element))
            .findFirst()
            .orElseThrow();
    var kind = WorkerSolveTarget.declaredKind(selected.binding(), target).orElseThrow();
    log.begin(directory);
    try (log) {
      return WorkerJobs.run(
          site,
          solve,
          selected.solver(),
          selected.problem(),
          new Name(element),
          selected.binding(),
          WorkerSolveTarget.orderedMembers(kind.solved().orElseThrow()),
          staged);
    }
  }

  /// Refuses an existing result file so the worker cannot overwrite it.
  private static void retain(Path directory, JsonObject result) throws IOException {
    byte[] bytes = CanonicalJson.write(result);
    Path path = directory.resolve("result.json");
    Files.write(path, bytes, StandardOpenOption.CREATE_NEW);
    Files.writeString(path, "\n", StandardCharsets.UTF_8, StandardOpenOption.APPEND);
  }

  /// Passes a broken output pipe through the solver callback boundary.
  private static void progress(OutputStream output, long done, OptionalLong total) {
    try {
      send(
          output,
          Map.of(
              "done",
              new JsonInteger(done),
              "total",
              total.isPresent() ? new JsonInteger(total.getAsLong()) : JsonNull.NULL));
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    }
  }

  /// Constructs the retained result and projects the proposed edit against the saved file.
  private static Reported result(
      Path site,
      String job,
      JsonObject checkpoint,
      WorkerSolve selected,
      String element,
      JobEnd end,
      Earlier earlier)
      throws IOException {
    String outcome =
        end instanceof JobEnd.Done ? "done" : end instanceof JobEnd.Stopped ? "stopped" : "failed";
    var members = new LinkedHashMap<String, JsonValue>();
    members.put("job", new JsonString(job));
    members.put("outcome", new JsonString(outcome));
    members.put("report", JobReport.wire(end));
    members.put("edit", JsonNull.NULL);
    members.put("refused", JsonNull.NULL);
    var edited = new LinkedHashMap<String, JsonValue>();
    if (end instanceof JobEnd.Done done) {
      var offered =
          WorkerResult.done(
              site,
              job,
              selected.binding(),
              element,
              selected.solver().component(),
              selected.problem(),
              done.solution(),
              Map.of());
      var initialization =
          new JsonObject(
              Map.of(
                  "rootUri",
                  new JsonString(site.toUri().toString()),
                  "capabilities",
                  new JsonObject(Map.of())));
      var load = selected.binding().facts().load().orElseThrow();
      var retained =
          new Delivery.Retained(
              Optional.of(selected.binding().id()),
              false,
              Optional.of(
                  new Delivery.Load(
                      load.fingerprints(),
                      load.uses(),
                      selected.binding().metadata().orElseThrow().kinds().stream()
                          .map(Delivery.Kind::of)
                          .toList(),
                      Optional.of(checkpoint),
                      0,
                      new Delivery.Current(initialization, List.of()))));
      var base = new LinkedHashMap<>(members);
      base.put("acceptance", offered.acceptance());
      var projected =
          WorkerResult.response(
              site,
              new JsonObject(base),
              retained,
              selected.binding(),
              earlier.store(),
              earlier.designs());
      members.put("edit", projected.members().get("edit"));
      if (projected.members().get("refused") instanceof JsonObject refusal) {
        members.put("refused", refusal.members().get("reason"));
      } else {
        offered
            .designs()
            .forEach(file ->
                edited.put(
                    file.path(),
                    new JsonString(new String(file.text().bytes(), StandardCharsets.UTF_8))));
      }
    }
    members.put("files", WorkerResult.files(site, job, WorkerResult.Retention.SAVED));
    return new Reported(new JsonObject(members), edited);
  }

  /// The design texts that earlier jobs of a run leave, which this job's offer applies to.
  private static Map<String, ToolText.Current> designs(JsonObject request) {
    var designs = new LinkedHashMap<String, ToolText.Current>();
    if (request.members().get("design") instanceof JsonObject held) {
      held.members()
          .forEach((path, text) ->
              designs.put(
                  path,
                  new ToolText.Current(
                      new EditorResult.Source(
                          ((JsonString) text).value().getBytes(StandardCharsets.UTF_8)),
                      JsonNull.NULL)));
    }
    return designs;
  }

  /// Answers a request for the solvers of the captured generation, which a run that solves every
  /// pending element selects from before any job starts.
  private static int list(OutputStream output, JsonObject checkpoint) throws IOException {
    var captured = WorkerSolve.capture(checkpoint);
    send(
        output,
        captured.isEmpty()
            ? Map.of("refused", new JsonString(Cause.INCOMPLETE_CAPTURE.text()))
            : StaleSchedule.Listing.of(captured.orElseThrow()).message());
    return 0;
  }

  /// The solved files that earlier jobs of a run proposed, and the member texts their digests are
  /// worked out again from.
  private static StaleOverlay overlay(Path site, JsonObject request) throws IOException {
    var proposed = new LinkedHashMap<String, Map<String, byte[]>>();
    if (request.members().get("solved") instanceof JsonObject solved) {
      for (var element : solved.members().entrySet()) {
        var members = new LinkedHashMap<String, byte[]>();
        for (var member : ((JsonObject) element.getValue()).members().entrySet()) {
          members.put(
              member.getKey(),
              Files.readAllBytes(site.resolve(((JsonString) member.getValue()).value())));
        }
        proposed.put(element.getKey(), members);
      }
    }
    var texts = new LinkedHashMap<String, byte[]>();
    if (request.members().get("texts") instanceof JsonObject held) {
      held.members()
          .forEach((element, text) ->
              texts.put(element, ((JsonString) text).value().getBytes(StandardCharsets.UTF_8)));
    }
    return new StaleOverlay(proposed, texts);
  }

  /// The store files that earlier jobs of a run staged, which this job's store stands on.
  private static Map<String, byte[]> staged(Path site, JsonObject request) throws IOException {
    var staged = new LinkedHashMap<String, byte[]>();
    if (request.members().get("store") instanceof JsonObject files) {
      for (var file : files.members().entrySet()) {
        staged.put(
            file.getKey(),
            Files.readAllBytes(site.resolve(((JsonString) file.getValue()).value())));
      }
    }
    return staged;
  }

  /// Gives the solver the owner's cancellation request while it runs.
  private static void cancel(BufferedReader reader, SolveJob solve) {
    try {
      if (reader.readLine() != null) solve.cancel();
    } catch (IOException _) {
      solve.cancel();
    }
  }

  /// Reads one canonical message from the owner.
  private static JsonObject read(BufferedReader reader) throws IOException {
    String line = reader.readLine();
    if (line == null) throw new IOException("standalone worker input ended");
    var parsed = CanonicalJson.read(line.getBytes(StandardCharsets.UTF_8));
    if (parsed instanceof ReadResult.Accepted accepted
        && accepted.value() instanceof JsonObject object) return object;
    throw new IOException("invalid standalone worker input");
  }

  private static String text(JsonObject value, String member) {
    return ((JsonString) Objects.requireNonNull(value.members().get(member))).value();
  }

  /// Writes one whole canonical message even when progress arrives on another thread.
  private static synchronized void send(OutputStream output, Map<String, JsonValue> members)
      throws IOException {
    output.write(CanonicalJson.write(new JsonObject(members)));
    output.write('\n');
    output.flush();
  }
}
