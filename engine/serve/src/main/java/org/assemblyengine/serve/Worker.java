package org.assemblyengine.serve;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.workspace.KeptErrors;
import org.jspecify.annotations.Nullable;

/// The worker of `ae serve`: it lists the tools and solvers supplied for a registered load and
/// refuses staged operations after their readiness and registration checks.
public final class Worker {
  private Worker() {}

  /// Supplies lists for a registered load without requiring the front to load authoring code.
  @FunctionalInterface
  public interface Lists {
    /// Returns the entries of the named list for the captured load.
    JsonArray entries(Delivery.Load load, String member) throws IOException;
  }

  /// Handles tool operations in the worker's loaded authoring implementation.
  @FunctionalInterface
  public interface Tools {
    /// Handles a request or notification with the retained state current for it.
    void handle(ChildChannel channel, JsonObject message, Delivery.Retained retained)
        throws IOException;
  }

  /// Handles job operations in the worker's loaded authoring implementation.
  @FunctionalInterface
  public interface Jobs {
    /// Handles a request with the retained state current for it.
    void handle(ChildChannel channel, JsonObject message, Delivery.Retained retained)
        throws IOException;

    /// Restores the front's completed job values before taking the next request.
    default void restore(JsonObject completed) throws IOException {}
  }

  /// What a begin, a scratch or a start names, and the member that names it.
  private enum Target {
    BEGIN("tool", "Unknown tool"),
    SCRATCH("tool", "Unknown tool"),
    START("solver", "Unknown solver");

    private final String member;
    private final String unknown;

    Target(String member, String unknown) {
      this.member = member;
      this.unknown = unknown;
    }
  }

  /// Answers what the front hands the worker until the front closes the pipe.
  public static int run(ChildChannel channel) throws IOException {
    return run(channel, (_, _) -> new JsonArray(List.of()));
  }

  /// Answers worker requests with lists supplied for known registered loads.
  public static int run(ChildChannel channel, Lists lists) throws IOException {
    @Nullable Tools noTools = null;
    @Nullable Jobs noJobs = null;
    return runWorker(channel, lists, noTools, noJobs);
  }

  /// Answers with a tool implementation as well as the registered lists.
  public static int run(ChildChannel channel, Lists lists, Tools tools) throws IOException {
    @Nullable Jobs noJobs = null;
    return runWorker(channel, lists, Objects.requireNonNull(tools, "worker tools"), noJobs);
  }

  /// Answers with tool and job implementations as well as the registered lists.
  public static int run(ChildChannel channel, Lists lists, Tools tools, Jobs jobs)
      throws IOException {
    return runWorker(
        channel,
        lists,
        Objects.requireNonNull(tools, "worker tools"),
        Objects.requireNonNull(jobs, "worker jobs"));
  }

  /// Shares one authoring executor between list loads, tools and jobs.
  public static int run(
      ChildChannel channel, Lists lists, Tools tools, Jobs jobs, ExecutorService authoring)
      throws IOException {
    return runWorker(channel, lists, tools, jobs, Objects.requireNonNull(authoring));
  }

  /// Takes messages in order until the front closes the worker's pipe.
  private static int runWorker(
      ChildChannel channel, Lists lists, @Nullable Tools tools, @Nullable Jobs jobs)
      throws IOException {
    @Nullable ExecutorService noAuthoringExecutor = null;
    return runWorker(channel, lists, tools, jobs, noAuthoringExecutor);
  }

  /// Takes inputs while the optional executor serializes authoring calls.
  private static int runWorker(
      ChildChannel channel,
      Lists lists,
      @Nullable Tools tools,
      @Nullable Jobs jobs,
      @Nullable ExecutorService authoring)
      throws IOException {
    KeptErrors.load();
    var retained = new Delivery.Retained(Optional.empty(), false, Optional.empty());
    for (Optional<Delivery> next = channel.take(); next.isPresent(); next = channel.take()) {
      switch (next.orElseThrow()) {
        case Delivery.Retained heard -> retained = heard;
        case Delivery.Completed completed -> {
          if (jobs != null) jobs.restore(completed.jobs());
        }
        case Delivery.Message message ->
            dispatch(channel, message.body(), retained, lists, tools, jobs, authoring);
        case Delivery.Begin _, Delivery.Unreadable _, Delivery.Activate _ ->
            throw new IllegalStateException("the front handed a worker an input of a compile");
      }
    }
    return 0;
  }

  /// Serializes authoring calls while allowing the input loop to handle running jobs.
  private static void dispatch(
      ChildChannel channel,
      byte[] body,
      Delivery.Retained retained,
      Lists lists,
      @Nullable Tools tools,
      @Nullable Jobs jobs,
      @Nullable ExecutorService authoring)
      throws IOException {
    if (authoring == null
        || !(CanonicalJson.readValue(body) instanceof ReadResult.Accepted(JsonObject message))
        || !(message.members().get("method") instanceof JsonString(String method))) {
      answer(channel, body, retained, lists, tools, jobs);
      return;
    }
    if (method.equals("ae/job/list")) {
      authoring.execute(() -> answerUnchecked(channel, body, retained, lists, tools, jobs));
    } else if (method.startsWith("ae/tool/")) {
      try {
        authoring.submit(() -> answerUnchecked(channel, body, retained, lists, tools, jobs)).get();
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        throw new IOException("worker interrupted", interrupted);
      } catch (ExecutionException failure) {
        KeptErrors.raiseMachineError(failure);
        throw new IOException("authoring call failed", failure.getCause());
      }
    } else {
      answer(channel, body, retained, lists, tools, jobs);
    }
  }

  /// Lets an asynchronous authoring failure end the worker.
  private static void answerUnchecked(
      ChildChannel channel,
      byte[] body,
      Delivery.Retained retained,
      Lists lists,
      @Nullable Tools tools,
      @Nullable Jobs jobs) {
    try {
      answer(channel, body, retained, lists, tools, jobs);
    } catch (IOException failure) {
      try {
        channel.close();
      } catch (IOException closeFailure) {
        failure.addSuppressed(closeFailure);
      }
      throw new UncheckedIOException(failure);
    }
  }

  /// Answers a request; a notification, a move or a cancel among them, has no effect.
  private static void answer(
      ChildChannel channel,
      byte[] body,
      Delivery.Retained retained,
      Lists lists,
      @Nullable Tools tools,
      @Nullable Jobs jobs)
      throws IOException {
    if (!(CanonicalJson.readValue(body) instanceof ReadResult.Accepted(JsonObject message))
        || !(message.members().get("method") instanceof JsonString(String method))) {
      return;
    }
    if (method.startsWith("ae/tool/") && message.members().containsKey("id")) {
      channel.toolCalling(message.members().get("id"));
    }
    if (tools != null && method.startsWith("ae/tool/") && !method.equals("ae/tool/list")) {
      tools.handle(channel, message, retained);
      return;
    }
    if (jobs != null && method.startsWith("ae/job/") && !method.equals("ae/job/list")) {
      jobs.handle(channel, message, retained);
      return;
    }
    if (!message.members().containsKey("id")) {
      return;
    }
    JsonValue id = message.members().get("id");
    var params = new Params(Optional.ofNullable(message.members().get("params")));
    channel.send(reply(id, method, params, retained, lists));
  }

  /// The answer to a request of the worker's namespaces, or `Method not found` for another.
  private static JsonObject reply(
      JsonValue id, String method, Params params, Delivery.Retained retained, Lists lists)
      throws IOException {
    return switch (method) {
      case "ae/tool/list" -> list(id, params, "tools", retained, lists);
      case "ae/job/list" -> list(id, params, "jobs", retained, lists);
      case "ae/tool/begin" -> targeted(id, params, retained, lists, Target.BEGIN);
      case "ae/tool/scratch" -> targeted(id, params, retained, lists, Target.SCRATCH);
      case "ae/job/start" ->
          params.value().filter(SurveyParams::names).isPresent()
              ? survey(id, params, retained, lists)
              : targeted(id, params, retained, lists, Target.START);
      case "ae/tool/insert", "ae/tool/remove", "ae/tool/commit", "ae/tool/cancel" ->
          unknown(id, params, "session", "Unknown session");
      case "ae/job/cancel", "ae/job/result", "ae/job/discard" ->
          unknown(id, params, "job", "Unknown job");
      default -> Messages.error(id, -32601, "Method not found");
    };
  }

  /// Lists what the components offer, for a request that takes no parameters.
  private static JsonObject list(
      JsonValue id, Params params, String member, Delivery.Retained retained, Lists lists)
      throws IOException {
    if (params.value().isPresent()) {
      return invalid(id);
    }
    if (retained.load().isEmpty()) {
      return Messages.error(id, -32801, "Content modified");
    }
    var load = retained.load().orElseThrow();
    var listed = new LinkedHashMap<String, JsonValue>();
    listed.put(member, lists.entries(load, member));
    // A site without surveys lists its jobs as it did before there were any.
    if (member.equals("jobs")) {
      JsonArray surveys = lists.entries(load, "surveys");
      if (!surveys.elements().isEmpty()) listed.put("surveys", surveys);
    }
    return Messages.result(id, new JsonObject(listed));
  }

  /// Refuses a survey's start in the order [#targeted] refuses a solve's.
  private static JsonObject survey(
      JsonValue id, Params params, Delivery.Retained retained, Lists lists) throws IOException {
    var read = params.value().flatMap(SurveyParams::read);
    if (read.isEmpty()) {
      return invalid(id);
    }
    if (retained.blocked()) {
      return compileStopped(id);
    }
    var request = read.orElseThrow();
    if (stale(retained, request.snapshot().map(JsonString::new).orElse(null))) {
      return Messages.error(id, -32801, "Content modified");
    }
    var name = new JsonString(request.survey());
    if (registered(
        lists.entries(retained.load().orElseThrow(), "surveys"),
        new JsonString(request.component()),
        name)) {
      return Messages.error(id, -32601, "Method not found");
    }
    return Messages.error(id, -32602, "Unknown survey", new JsonObject(Map.of("survey", name)));
  }

  private static JsonObject compileStopped(JsonValue id) {
    var data = new JsonObject(Map.of("reason", new JsonString("time_limit")));
    return Messages.error(id, -32803, "Compile stopped", data);
  }

  /// Whether no snapshot or load is retained, or the request names another snapshot.
  private static boolean stale(Delivery.Retained retained, @Nullable JsonValue named) {
    boolean other =
        named != null && !retained.snapshot().map(JsonString::new).equals(Optional.of(named));
    return retained.snapshot().isEmpty() || other || retained.load().isEmpty();
  }

  /// Whether a list has an entry of this component and name.
  private static boolean registered(JsonArray entries, JsonValue component, JsonValue name) {
    return entries.elements().stream()
        .anyMatch(entry ->
            entry instanceof JsonObject object
                && component.equals(object.members().get("component"))
                && name.equals(object.members().get("name")));
  }

  /// Refuses a begin, a scratch or a start by its parameters, then by a compile that may not run
  /// for the current inputs, then by a snapshot other than the retained one or none retained, then
  /// by the captured load and the named tool or solver.
  private static JsonObject targeted(
      JsonValue id, Params params, Delivery.Retained retained, Lists lists, Target target)
      throws IOException {
    Optional<JsonValue> snapshot =
        target == Target.SCRATCH
            ? params.member("snapshot")
            : params.at("target").member("snapshot");
    boolean named = params.string("component") && params.string(target.member);
    boolean wrongSnapshot = snapshot.filter(value -> !(value instanceof JsonString)).isPresent();
    if (!named || !placed(params, target) || wrongSnapshot) {
      return invalid(id);
    }

    if (retained.blocked()) {
      return compileStopped(id);
    }

    if (stale(retained, snapshot.orElse(null))) {
      return Messages.error(id, -32801, "Content modified");
    }
    String member = target == Target.START ? "jobs" : "tools";
    JsonValue component = params.member("component").orElseThrow();
    JsonValue name = params.member(target.member).orElseThrow();
    if (registered(lists.entries(retained.load().orElseThrow(), member), component, name)) {
      return Messages.error(id, -32601, "Method not found");
    }
    return unknown(id, params, target.member, target.unknown);
  }

  /// Whether a scratch names its file, kind and name, and a begin or a start its target's file and
  /// start.
  private static boolean placed(Params params, Target target) {
    if (target == Target.SCRATCH) {
      return params.string("path") && params.string("kind") && params.string("name");
    }
    Params place = params.at("target");
    Params start = place.at("start");
    return place.string("path") && start.count("line") && start.count("character");
  }

  /// Refuses a request naming what no component registers, or no session or job, with the name it
  /// gave.
  private static JsonObject unknown(JsonValue id, Params params, String member, String message) {
    if (!params.string(member)) {
      return invalid(id);
    }
    JsonValue name = params.member(member).orElseThrow();
    return Messages.error(id, -32602, message, new JsonObject(Map.of(member, name)));
  }

  private static JsonObject invalid(JsonValue id) {
    return Messages.error(id, -32602, "Invalid params");
  }
}
