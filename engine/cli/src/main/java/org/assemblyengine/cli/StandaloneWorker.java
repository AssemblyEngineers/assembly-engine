package org.assemblyengine.cli;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Properties;
import java.util.TimeZone;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import org.assemblyengine.authoring.JobEnd;
import org.assemblyengine.authoring.SolveJob;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.logging.Logging;
import org.assemblyengine.serve.Delivery;

/// Runs captured standalone jobs in order, with a new binding and new part loaders for each.
final class StandaloneWorker {
  private StandaloneWorker() {}

  /// Only a successful request can leave this worker available for another.
  static int run(InputStream input, OutputStream output, WorkerLog log) throws IOException {
    var reader = new StandaloneInput(input);
    var defaults = Defaults.capture();
    var captures = new StaleCapture();
    while (true) {
      var request = reader.next();
      if (request.isEmpty() || !dispatch(reader, output, log, request.orElseThrow(), captures))
        return 0;
      defaults.restore();
    }
  }

  /// Parts can change these settings in registration, listing or a solve. Keep the launch values,
  /// including a locale that differs by category, outside every request.
  private record Defaults(
      Properties properties, Locale locale, Locale display, Locale format, TimeZone zone) {
    /// Read the default zone first because it can initialize user.timezone.
    static Defaults capture() {
      var zone = TimeZone.getDefault();
      return new Defaults(
          (Properties) System.getProperties().clone(),
          Locale.getDefault(),
          Locale.getDefault(Locale.Category.DISPLAY),
          Locale.getDefault(Locale.Category.FORMAT),
          zone);
    }

    /// Restore the general locale first as it also resets both category defaults.
    void restore() {
      System.setProperties((Properties) properties.clone());
      if (!locale.equals(Locale.getDefault())) Locale.setDefault(locale);
      if (!display.equals(Locale.getDefault(Locale.Category.DISPLAY)))
        Locale.setDefault(Locale.Category.DISPLAY, display);
      if (!format.equals(Locale.getDefault(Locale.Category.FORMAT)))
        Locale.setDefault(Locale.Category.FORMAT, format);
      TimeZone.setDefault(zone);
    }
  }

  /// A fresh thread also drops the previous part's thread locals and interruption state.
  private static boolean dispatch(
      StandaloneInput reader,
      OutputStream output,
      WorkerLog log,
      JsonObject request,
      StaleCapture captures)
      throws IOException {
    var task =
        new FutureTask<>(() -> {
          log.isolate();
          ServeChild.authoringOutput(log);
          return respond(reader, output, log, request, captures);
        });
    var thread = Thread.ofPlatform().start(task);
    try {
      thread.join();
      return task.get();
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new IOException("standalone worker interrupted", interrupted);
    } catch (ExecutionException failure) {
      switch (Objects.requireNonNullElse(failure.getCause(), failure)) {
        case IOException io -> throw io;
        case RuntimeException fault -> throw fault;
        case Error fault -> throw fault;
        default -> throw new IllegalStateException("standalone worker failed", failure);
      }
    }
  }

  /// Reads the captured request, then runs only after the owner registers the job.
  private static boolean respond(
      StandaloneInput reader,
      OutputStream output,
      WorkerLog log,
      JsonObject request,
      StaleCapture captures)
      throws IOException {
    if (request.members().equals(Map.of("releaseCapture", JsonNull.NULL))) {
      captures.clear();
      send(output, Map.of("released", JsonNull.NULL));
      return true;
    }
    Path site = Path.of(text(request, "site"));
    if (!site.isAbsolute()) throw new IOException("standalone worker needs an absolute world path");
    System.setProperty("user.dir", site.toString());
    var captured = captures.read(site, request);
    if (captured.isEmpty()) {
      answer(output, Map.of("refused", new JsonString(Cause.INCOMPLETE_CAPTURE.text())));
      return false;
    }
    if (request.members().containsKey("list")) {
      answer(
          output,
          StaleSchedule.Listing.of(WorkerSolve.loadCatalog(captured.orElseThrow())).message());
      return true;
    }
    return job(reader, output, log, request, site, captured.orElseThrow());
  }

  /// The solve a job can start for. A selection with none ends the request here, with why.
  private static Optional<WorkerSolve> ready(OutputStream output, WorkerSolve.Selection selection)
      throws IOException {
    switch (selection) {
      case WorkerSolve.Selection.Ready(var solve) -> {
        return Optional.of(solve);
      }
      case WorkerSolve.Selection.Refused(var cause) ->
          answer(output, Map.of("refused", new JsonString(cause.text())));
      case WorkerSolve.Selection.Unloaded(var findings) ->
          answer(output, Map.of("unloaded", UnloadedParts.message(findings)));
    }
    return Optional.empty();
  }

  /// A fresh registration and an independent binding for the current proposals.
  private static boolean job(
      StandaloneInput reader,
      OutputStream output,
      WorkerLog log,
      JsonObject request,
      Path site,
      WorkerSolve.Capture captured)
      throws IOException {
    boolean stale = request.members().containsKey("stale");
    var earlier = new Earlier(staged(site, request), designs(request), stale);
    String component = text(request, "component");
    String element = text(request, "element");
    var ready =
        ready(
            output,
            WorkerSolve.select(
                captured,
                overlay(site, request),
                component,
                new Name(text(request, "solver")),
                element));
    if (ready.isEmpty()) return false;
    var selected = ready.orElseThrow();
    send(output, Map.of("ready", new JsonString(selected.binding().id())));
    var acknowledged = reader.next();
    if (acknowledged.isEmpty()) return false;
    String job = text(acknowledged.orElseThrow(), "job");
    var jobs = JobPaths.captured(site, selected.binding());
    Path directory = jobs.directory(job);
    Files.createDirectory(directory);
    if (stale) send(output, Map.of("directory", new JsonString(job)));

    var solve = new SolveJob(selected.catalog(), (done, total) -> progress(output, done, total));
    JobEnd end;
    reader.begin(solve);
    try {
      end = solve(site, directory, log, selected, element, earlier.store(), solve);
    } finally {
      reader.end();
    }
    if (end instanceof JobEnd.Ended) {
      // After a cancel the command waits for this process to exit, which writes the log. Waiting
      // for
      // the log here as well would only take time from the limit for a cancel.
      send(output, Map.of("cancelled", JsonNull.NULL));
      return false;
    }
    Reported reported;
    try {
      reported = result(jobs, job, selected, element, end, earlier);
    } catch (IllegalArgumentException invalid) {
      CommandLog.jobFailed(invalid);
      String summary = invalid.getClass().getName() + ": " + invalid.getMessage();
      var failed = new JobEnd.Failed(summary);
      reported = result(jobs, job, selected, element, failed, earlier);
    }
    var result = reported.result();
    // Only the command can finish a guarded offer, once it has checked the whole review.
    boolean done = new JsonString("done").equals(result.members().get("outcome"));
    if ((!stale && reported.evidence().isEmpty()) || !done) {
      retain(directory, result);
    }
    var reply = reply(reported, earlier);
    StopPlaces.add(reply, end, selected.binding(), StopPlaces.Destination.STANDALONE);
    var waits = selected.problem().waitingFor();
    if (stale && !waits.isEmpty()) {
      var reasons = new LinkedHashMap<String, JsonValue>();
      waits.forEach((name, reason) -> reasons.put(name, new JsonString(reason)));
      reply.put("waitingFor", new JsonObject(reasons));
    }
    answer(output, reply);
    return (stale && !waits.isEmpty())
        || (done && (stale || JsonBoolean.TRUE.equals(request.members().get("reuse"))));
  }

  /// Send the staged design alongside the result, outside the saved job.
  private static Map<String, JsonValue> reply(Reported reported, Earlier earlier) {
    var message = new LinkedHashMap<String, JsonValue>();
    message.put("result", reported.result());
    reported.evidence().ifPresent(proof -> message.put("evidence", proof));
    // The jobs that follow in the run capture the design with this job's edits applied.
    if (earlier.stale() && !reported.edited().isEmpty()) {
      message.put("design", new JsonObject(reported.edited()));
    }
    return message;
  }

  /// What the earlier jobs of a run stand in place of: store files and design texts.
  private record Earlier(
      Map<String, byte[]> store, Map<String, ToolText.Current> designs, boolean stale) {}

  /// A job's result with the text of each design file its offer edits.
  private record Reported(
      JsonObject result, Map<String, JsonValue> edited, Optional<JsonObject> evidence) {}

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
          new Name(WorkerBinding.local(element)),
          selected.binding(),
          WorkerSolveTarget.orderedMembers(kind.solved().orElseThrow()),
          staged);
    }
  }

  /// Refuses an existing result file so the worker cannot overwrite it.
  static void retain(Path directory, JsonObject result) throws IOException {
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
      JobPaths jobs, String job, WorkerSolve selected, String element, JobEnd end, Earlier earlier)
      throws IOException {
    Path site = jobs.root();
    var members = new LinkedHashMap<String, JsonValue>();
    members.put("job", new JsonString(job));
    members.put("outcome", new JsonString(JobReport.outcome(end)));
    members.put("report", JobReport.wire(end, selected.problem().reports(), jobs));
    members.put("edit", JsonNull.NULL);
    members.put("refused", JsonNull.NULL);
    var edited = new LinkedHashMap<String, JsonValue>();
    Optional<JsonObject> evidence = Optional.empty();
    if (end instanceof JobEnd.Done done) {
      var offered =
          WorkerResult.done(
              jobs,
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
                      Optional.empty(),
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
        // A refused ordinary result has no operations to approve or publish. Keep its report
        // and artifacts, but never include it in a batch or a guarded review.
        if (earlier.stale() || SolveGuard.required(offered.acceptance())) {
          throw new IllegalArgumentException(
              element + " cannot offer changed inputs " + WorkerResult.text(refusal, "reason"));
        }
        members.put("refused", refusal.members().get("reason"));
      } else {
        // Even an ordinary job in a run needs its original capture if a later job asks for a guard.
        if (jobs.layout() != null || earlier.stale() || SolveGuard.required(offered.acceptance())) {
          evidence = Optional.of(SolveInputsProof.draft(selected.binding(), offered));
        }
        offered
            .designs()
            .forEach(file ->
                edited.put(
                    file.path(),
                    new JsonString(new String(file.text().bytes(), StandardCharsets.UTF_8))));
      }
    }
    members.put("files", WorkerResult.files(jobs, job, WorkerResult.Retention.SAVED));
    return new Reported(new JsonObject(members), edited, evidence);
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

  /// The solved files that earlier jobs of a run proposed, and the member texts their digests are
  /// worked out again from.
  static StaleOverlay overlay(Path site, JsonObject request) throws IOException {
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
    return new StaleOverlay(proposed, texts, StaleOverlay.readSlots(request));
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

  private static String text(JsonObject value, String member) {
    return ((JsonString) Objects.requireNonNull(value.members().get(member))).value();
  }

  /// Sends the answer that ends a request. The command may kill this process as soon as it has the
  /// answer, so the log lines that say what went wrong are written first.
  private static void answer(OutputStream output, Map<String, JsonValue> members)
      throws IOException {
    Logging.writeOut();
    send(output, members);
  }

  /// Writes one whole canonical message even when progress arrives on another thread.
  private static synchronized void send(OutputStream output, Map<String, JsonValue> members)
      throws IOException {
    output.write(CanonicalJson.write(new JsonObject(members)));
    output.write('\n');
    output.flush();
  }
}
