package org.assemblyengine.lsp;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.EditorResult.Check;
import org.assemblyengine.engine.editor.EditorResult.CheckName;
import org.assemblyengine.engine.editor.EditorResult.CheckState;
import org.assemblyengine.engine.editor.EditorResult.Stored;
import org.assemblyengine.engine.editor.EditorResult.StoredName;

/// Projects what one published compile used, did and found, so a client can show which checks ran,
/// which found problems, which could not run and why, which editor features are missing, and how
/// many findings are errors, warnings or solves an element waits for.
final class StatusProjection {
  private StatusProjection() {}

  /// The status of a published compile.
  ///
  /// @param compile the session's sequence number of the published compile
  /// @param context the context generation the compile used
  /// @param versions the open buffer versions the compile used
  /// @param result what the compile used, did and found
  static JsonObject status(
      int compile, int context, Map<String, Integer> versions, EditorResult result) {
    EditorResult.Status status = result.status();
    var members = new LinkedHashMap<String, JsonValue>();
    members.put("compile", new JsonInteger(compile));
    members.put("context", new JsonInteger(context));
    members.put("versions", versions(versions));
    members.put("snapshot", stored(status.snapshot()));
    members.put("registry", stored(status.registry()));
    members.put("counts", counts(result.diagnostics()));
    members.put(
        "checks",
        new JsonArray(status.checks().stream().<JsonValue>map(StatusProjection::check).toList()));
    members.put("unavailable", unavailable(status));
    return new JsonObject(members);
  }

  /// The errors and warnings by effective standing, whatever file they are in, and the elements
  /// that wait for a solve. A dependency that waits only because of another element's solve adds no
  /// element.
  private static JsonObject counts(List<EditorResult.Diagnostic> findings) {
    var waiting = new TreeSet<String>(CodePointOrder.INSTANCE);
    for (EditorResult.Diagnostic diagnostic : findings) {
      if (diagnostic.finding().pendingSolve()
          && diagnostic.finding() instanceof Finding.Named named) {
        waiting.add(named.name());
      }
    }

    var members = new LinkedHashMap<String, JsonValue>();
    members.put("errors", new JsonInteger(count(findings, Finding.Standing.ERROR)));
    members.put("warnings", new JsonInteger(count(findings, Finding.Standing.WARNING)));
    members.put("pendingSolves", new JsonInteger(waiting.size()));
    return new JsonObject(members);
  }

  private static int count(List<EditorResult.Diagnostic> findings, Finding.Standing standing) {
    return (int) findings.stream().filter(diagnostic -> diagnostic.standing() == standing).count();
  }

  /// The versions as a JSON object keyed by site-relative path.
  static JsonObject versions(Map<String, Integer> versions) {
    var sorted = new TreeMap<String, JsonValue>(CodePointOrder.INSTANCE);
    versions.forEach((path, version) -> sorted.put(path, new JsonInteger(version)));
    return new JsonObject(sorted);
  }

  /// One stored input's state and identity.
  private static JsonObject stored(Stored stored) {
    var members = new LinkedHashMap<String, JsonValue>();
    switch (stored) {
      case Stored.Unselected _ -> members.put("state", new JsonString("unselected"));
      case Stored.Loaded loaded -> {
        members.put("state", new JsonString("loaded"));
        members.put("selector", new JsonString(loaded.selector()));
        members.put("digest", new JsonString(loaded.digest()));
        members.put("path", new JsonString(loaded.path()));
      }
      case Stored.Unusable unusable -> {
        members.put("state", new JsonString("unusable"));
        members.put("selector", new JsonString(unusable.selector()));
        members.put("cause", new JsonString(unusable.cause().text()));
      }
      case Stored.Incompatible incompatible -> {
        members.put("state", new JsonString("incompatible"));
        members.put("selector", new JsonString(incompatible.selector()));
        members.put("digest", new JsonString(incompatible.digest()));
        members.put("path", new JsonString(incompatible.path()));
        members.put("cause", new JsonString(incompatible.cause().text()));
      }
    }
    return new JsonObject(members);
  }

  /// One check's name, state and missing inputs.
  private static JsonObject check(Check check) {
    var members = new LinkedHashMap<String, JsonValue>();
    members.put("name", new JsonString(text(check.name())));
    members.put("state", new JsonString(check.state().name().toLowerCase(Locale.ROOT)));
    if (check.state() == CheckState.UNAVAILABLE) {
      members.put("missing", names(check.missing()));
    }
    return new JsonObject(members);
  }

  /// The editor features this compile cannot serve, with the inputs each needs.
  private static JsonArray unavailable(EditorResult.Status status) {
    var features = new ArrayList<JsonValue>();
    boolean world =
        status.checks().stream()
            .anyMatch(check ->
                check.name() == CheckName.WORLD
                    && (check.state() == CheckState.PASSED
                        || check.state() == CheckState.PROBLEMS));
    if (!world) {
      features.add(
          feature(
              "element_cells",
              List.of(StoredName.SNAPSHOT, StoredName.REGISTRY),
              "Element cells and boxes need a lowering against a stored snapshot and registry."));
    }
    if (!(status.registry() instanceof Stored.Loaded
        || status.registry() instanceof Stored.Incompatible)) {
      features.add(
          feature(
              "block_id_completion",
              List.of(StoredName.REGISTRY),
              "Block id completion lists the blocks of a stored registry dump."));
    }
    return new JsonArray(features);
  }

  /// One unavailable feature, the inputs it needs and why.
  private static JsonObject feature(String name, List<StoredName> requires, String reason) {
    var members = new LinkedHashMap<String, JsonValue>();
    members.put("feature", new JsonString(name));
    members.put("requires", names(requires));
    members.put("reason", new JsonString(reason));
    return new JsonObject(members);
  }

  /// The protocol names of stored inputs.
  private static JsonArray names(List<StoredName> names) {
    return new JsonArray(
        names.stream()
            .<JsonValue>map(name -> new JsonString(name.name().toLowerCase(Locale.ROOT)))
            .toList());
  }

  /// A check's protocol name.
  static String text(CheckName name) {
    return name.name().toLowerCase(Locale.ROOT);
  }
}
