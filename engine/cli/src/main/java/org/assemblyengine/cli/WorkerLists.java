package org.assemblyengine.cli;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.assemblyengine.authoring.AuthoringParts;
import org.assemblyengine.authoring.Catalog;
import org.assemblyengine.authoring.OfferedSolver;
import org.assemblyengine.authoring.OfferedSurvey;
import org.assemblyengine.authoring.OfferedTool;
import org.assemblyengine.authoring.PartsLoad;
import org.assemblyengine.authoring.api.BoxGesture;
import org.assemblyengine.authoring.api.Handle;
import org.assemblyengine.authoring.api.SequenceGesture;
import org.assemblyengine.authoring.api.SequencePreviewTool;
import org.assemblyengine.authoring.api.Tool;
import org.assemblyengine.authoring.api.ToolGesture;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.SocketFacts;
import org.assemblyengine.engine.solve.LockedComponent;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.serve.Delivery;
import org.assemblyengine.serve.ToolBinding;
import org.assemblyengine.serve.Worker;

/// Reads and lists a registered load in the worker process.
final class WorkerLists implements Worker.Lists {
  private final Engine engine;
  private Map<String, String> fingerprints = Map.of();
  private EditorResult.Aspects aspects = EditorResult.Aspects.UNAVAILABLE;
  private SocketFacts.Batch sockets = SocketFacts.Batch.UNAVAILABLE;
  private boolean loaded;
  private Registration registration = new Unavailable();

  /// Registration either kept a catalog or loaded no part.
  private sealed interface Registration permits Available, Unavailable {}

  /// The catalog created by successful registration.
  private record Available(Catalog catalog) implements Registration {}

  /// No catalog was registered.
  private record Unavailable() implements Registration {}

  WorkerLists(Path site) {
    this(new Engine(site));
  }

  WorkerLists(Engine engine) {
    this.engine = engine;
  }

  /// Use the engine that checked the worker's archives for every subsequent tool request.
  Engine engine() {
    return engine;
  }

  @Override
  public JsonArray entries(Delivery.Load load, String member) throws IOException {
    if (!member.equals("tools") && !member.equals("jobs") && !member.equals("surveys")) {
      throw new IllegalArgumentException("unknown list " + member);
    }
    Optional<Catalog> catalog = catalog(load);
    if (catalog.isEmpty()) {
      return new JsonArray(List.of());
    }
    Catalog registered = catalog.orElseThrow();
    return switch (member) {
      case "tools" ->
          new JsonArray(
              registered.tools().stream()
                  .filter(tool -> load.uses().contains(tool.component()))
                  .map(tool -> tool(tool, load.uses(), aspects))
                  .toList());
      case "jobs" ->
          new JsonArray(
              registered.solvers().stream()
                  .filter(solver -> load.uses().contains(solver.component()))
                  .map(WorkerLists::solver)
                  .toList());
      case "surveys" ->
          new JsonArray(
              registered.surveys().stream()
                  .filter(survey -> load.uses().contains(survey.component()))
                  .map(WorkerLists::survey)
                  .toList());
      default -> throw new IllegalArgumentException("unknown list " + member);
    };
  }

  /// Keeps the loaded catalog so sessions call the same tool instance that was registered.
  Optional<Catalog> catalog(Delivery.Load load) throws IOException {
    if (!sameRegistration(load)) {
      read(load);
    }
    return switch (registration) {
      case Available available -> Optional.of(available.catalog());
      case Unavailable _ -> Optional.empty();
    };
  }

  /// Whether this generation has already failed registration in this worker.
  boolean knownUnavailable(Delivery.Load load) {
    return sameRegistration(load) && registration instanceof Unavailable;
  }

  /// Reuse a catalog only for the checked declarations that produced it.
  private boolean sameRegistration(Delivery.Load load) {
    return loaded
        && fingerprints.equals(load.fingerprints())
        && aspects.equals(load.aspects())
        && sockets.equals(load.sockets());
  }

  /// Creates a catalog from one retained generation, independent of discovery's current load.
  Optional<Catalog> capturedCatalog(
      EditorResult.RegisteredLoad load, EditorResult.Metadata metadata) throws IOException {
    Optional<List<LockedComponent>> parts;
    try {
      parts = Engine.capturedRegistration(load, metadata);
    } catch (EngineIoException failure) {
      report(failure);
      return Optional.empty();
    }
    return parts.isEmpty()
        ? Optional.empty()
        : captured(
            AuthoringParts.load(
                parts.orElseThrow(),
                metadata.kinds(),
                metadata.registeredAspects(),
                metadata.sockets()));
  }

  /// Returns the retained catalog or reports the registration refusal.
  static Optional<Catalog> captured(PartsLoad result) {
    return switch (result) {
      case PartsLoad.Loaded success -> Optional.of(success.catalog());
      case PartsLoad.Refused refused -> {
        report(refused.findings());
        yield Optional.empty();
      }
      case PartsLoad.Threw failed -> {
        report(failed.thrown());
        yield Optional.empty();
      }
    };
  }

  /// Checks all jars before any part loads, then registers the parts once.
  private void read(Delivery.Load load) throws IOException {
    Map<String, String> mapping = load.fingerprints();
    List<EditorResult.Kind> kinds = load.kinds().stream().map(Delivery.Kind::declaration).toList();
    var ordered = new TreeMap<String, String>(CodePointOrder.INSTANCE);
    ordered.putAll(mapping);
    fingerprints = Map.copyOf(mapping);
    aspects = load.aspects();
    sockets = load.sockets();
    loaded = true;
    registration = new Unavailable();
    // Replay only a complete capture. Older loads without library captures still support
    // fingerprint discovery. With no Engine facts, the authoring batch refuses any sockets.
    if (sockets.openings().isEmpty() && load.checkpoint().isPresent()) {
      var binding = ToolBinding.read(load.checkpoint().orElseThrow());
      var retained = binding.facts().load();
      if (retained.isPresent()
          && retained.orElseThrow().jars().isPresent()
          && retained.orElseThrow().libraries().isPresent()
          && retained.orElseThrow().fingerprints().equals(fingerprints)
          && binding.metadata().isPresent()) {
        capturedCatalog(retained.orElseThrow(), binding.metadata().orElseThrow())
            .ifPresent(catalog -> registration = new Available(catalog));
        return;
      }
    }
    Outcome<List<LockedComponent>> outcome;
    try {
      outcome = engine.authoringParts(ordered);
    } catch (EngineIoException failure) {
      report(failure);
      return;
    }
    switch (outcome) {
      case Outcome.Refused<List<LockedComponent>> refused -> report(refused.findings());
      case Outcome.Done<List<LockedComponent>> done ->
          registered(AuthoringParts.load(done.value(), kinds, aspects, sockets));
    }
  }

  /// Holds the catalog or reports why no part was loaded.
  private void registered(PartsLoad result) {
    switch (result) {
      case PartsLoad.Loaded success -> registration = new Available(success.catalog());
      case PartsLoad.Refused refused -> report(refused.findings());
      case PartsLoad.Threw failed -> report(failed.thrown());
    }
  }

  private static void report(Throwable failure) {
    CommandLog.failed(failure);
    ProcessStreams.err().println(Lines.fault(Faults.of(failure)));
  }

  private static void report(List<Finding> findings) {
    CommandLog.refused(findings);
    findings.forEach(finding -> ProcessStreams.err().println(Lines.finding(finding)));
  }

  /// A listed tool and its handles.
  private static JsonValue tool(OfferedTool tool, List<String> uses, EditorResult.Aspects aspects) {
    var declaration = tool.declaration();
    var fields = new LinkedHashMap<String, JsonValue>();
    fields.put("component", new JsonString(tool.component()));
    fields.put("name", new JsonString(declaration.name().text()));
    fields.put("kinds", names(declaration.kinds()));
    fields.put("picks", ToolInputs.declaredPicks(declaration, uses, aspects));
    fields.put("ranges", ToolInputs.declaredRanges(declaration));
    fields.put(
        "handles", new JsonArray(declaration.handles().stream().map(WorkerLists::handle).toList()));

    declaration
        .gesture()
        .ifPresent(gesture -> fields.put("gesture", gesture(gesture, declaration.tool())));
    return new JsonObject(fields);
  }

  /// Publishes only the declaration, not the positions of a session.
  private static JsonObject gesture(ToolGesture declaration, Tool tool) {
    return switch (declaration) {
      case BoxGesture _ -> new JsonObject(Map.of("type", new JsonString("box")));
      case SequenceGesture(int min, int max, boolean closed) -> {
        var fields = new LinkedHashMap<String, JsonValue>();
        fields.put("type", new JsonString("sequence"));
        fields.put("min", new JsonInteger(min));
        fields.put("max", new JsonInteger(max));
        fields.put("closed", closed ? JsonBoolean.TRUE : JsonBoolean.FALSE);
        if (tool instanceof SequencePreviewTool) fields.put("preview", JsonBoolean.TRUE);
        yield new JsonObject(fields);
      }
    };
  }

  /// A listed solver.
  private static JsonValue solver(OfferedSolver solver) {
    var declaration = solver.declaration();
    return new JsonObject(
        Map.of(
            "component",
            new JsonString(solver.component()),
            "name",
            new JsonString(declaration.name().text()),
            "kinds",
            names(declaration.kinds())));
  }

  /// A listed survey and its settings in the order declared, each with the facts of its
  /// presentation beside its name, type, presence and words.
  private static JsonValue survey(OfferedSurvey survey) {
    var settings = new ArrayList<JsonValue>();
    for (Member setting : survey.declaration().settings()) {
      var fields = new LinkedHashMap<String, JsonValue>();
      var presented = survey.presentation().members().get(setting.name().text());
      if (presented != null) fields.putAll(presented.facts().members());
      fields.put("name", new JsonString(setting.name().text()));
      fields.put("type", new JsonString(setting.type().name()));
      fields.put(
          "presence",
          new JsonString(setting.presence() == Member.Presence.REQUIRED ? "required" : "optional"));
      fields.put(
          "words",
          setting.type() == Member.Type.CHOICE
              ? new JsonArray(setting.choices().stream().<JsonValue>map(JsonString::new).toList())
              : JsonNull.NULL);
      settings.add(new JsonObject(fields));
    }
    return new JsonObject(
        Map.of(
            "component",
            new JsonString(survey.component()),
            "name",
            new JsonString(survey.declaration().name().text()),
            "settings",
            new JsonArray(settings)));
  }

  /// Kind names in code point order.
  private static JsonArray names(List<Name> names) {
    return new JsonArray(
        names.stream()
            .map(Name::text)
            .sorted(CodePointOrder.INSTANCE)
            .<JsonValue>map(JsonString::new)
            .toList());
  }

  /// A handle's name, axes and snap.
  private static JsonValue handle(Handle handle) {
    return new JsonObject(
        Map.of(
            "name",
            new JsonString(handle.name().text()),
            "axes",
            new JsonArray(
                handle.axes().stream()
                    .<JsonValue>map(
                        axis -> new JsonString(axis.name().toLowerCase(java.util.Locale.ROOT)))
                    .toList()),
            "snap",
            new JsonInteger(handle.snap())));
  }
}
