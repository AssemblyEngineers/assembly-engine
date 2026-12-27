package org.assemblyengine.cli;

import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.serve.ToolBinding;

/// Captures the inputs the file envelope alone cannot prove. A target and its direct references can
/// supply data files, including the target's own history, without a continuing digest edge.
final class SolveInputsProof {
  private SolveInputsProof() {}

  /// A worker's private draft, including the actual proposed text for each edit.
  static JsonObject draft(ToolBinding binding, WorkerResult.Done result) {
    var acceptance = new LinkedHashMap<>(result.acceptance().members());
    acceptance.putAll(result.reviewAnswers().members());
    String target = WorkerResult.text(result.acceptance(), "element");
    var facts = binding.facts();
    var inputs =
        capture(
            binding.metadata().orElseThrow(),
            facts.load().orElseThrow(),
            facts.authoring().orElseThrow(),
            facts.elements(),
            target);
    var after = new LinkedHashMap<String, JsonValue>();
    for (var file : result.designs()) {
      after.put(
          file.path(), new JsonString(new String(file.text().bytes(), StandardCharsets.UTF_8)));
    }
    return new JsonObject(
        Map.of(
            "acceptance",
            new JsonObject(acceptance),
            "inputs",
            inputs,
            "after",
            new JsonObject(after)));
  }

  /// Rebuilds the identity of this job's actual pre-edit inputs after preceding proposals.
  static void check(EditorResult result, SolveEvidence evidence) {
    String target = WorkerResult.text(evidence.acceptance(), "element");
    var bound = result.bound().orElseThrow();
    var inputs =
        capture(
            result.metadata().orElseThrow(),
            bound.registeredLoad().orElseThrow(),
            bound.authoring().orElseThrow(),
            bound.elements(),
            target);
    for (var entry : inputs.members().entrySet()) {
      if (!entry.getValue().equals(evidence.inputs().members().get(entry.getKey()))) {
        throw new IllegalArgumentException(target + " has changed " + entry.getKey());
      }
    }
    if (!inputs.equals(evidence.inputs())) {
      throw new IllegalArgumentException(target + " has unknown captured inputs");
    }
    if (evidence.acceptance().members().get("peerPresence") instanceof JsonObject peers) {
      checkPeers(result.metadata().orElseThrow(), bound.elements(), peers);
    }
  }

  /// Compare only the peers supplied to this job. A later narrower peer query can use the same
  /// check without treating the entire kind as part of the answer.
  private static void checkPeers(
      EditorResult.Metadata metadata, List<EditorResult.Element> elements, JsonObject peers) {
    var remaining = new LinkedHashMap<>(peers.members());
    for (var element : elements) {
      var expected = remaining.remove(element.name());
      if (expected == null) continue;
      var present = WorkerBinding.peerPresence(kind(metadata, element), element);
      if (!expected.equals(present)) {
        throw new IllegalArgumentException("changed written members of peer " + element.name());
      }
    }
    if (!remaining.isEmpty()) {
      throw new IllegalArgumentException("missing peer " + remaining.keySet().iterator().next());
    }
  }

  /// All roles in the captured problem, including absent stored selections, have explicit
  /// identities. A changed selector pointing to the same stored file keeps its identity.
  private static JsonObject capture(
      EditorResult.Metadata metadata,
      EditorResult.RegisteredLoad load,
      EditorResult.AuthoringCapture authoring,
      List<EditorResult.Element> elements,
      String target) {
    var constraints = authoring.constraints().orElseThrow();
    var components = new LinkedHashMap<String, JsonValue>();
    load.fingerprints()
        .forEach((id, fingerprint) -> components.put(id, new JsonString(fingerprint)));
    var uses = new JsonArray(load.uses().stream().<JsonValue>map(JsonString::new).toList());
    return new JsonObject(
        Map.of(
            "components", new JsonObject(components),
            "uses", uses,
            "snapshot", snapshot(constraints.world().orElseThrow()),
            "registry", registry(constraints.registry().orElseThrow()),
            "named", named(metadata, elements, target, authoring)));
  }

  /// The content-addressed path names the checked snapshot and, for a manifest, its tiles.
  private static JsonValue snapshot(EditorResult.WorldSelection world) {
    return switch (world) {
      case EditorResult.WorldSelection.Absent _ -> JsonNull.NULL;
      case EditorResult.WorldSelection.Selected selected -> new JsonString(selected.path());
    };
  }

  /// A compile which could not restore the selected dump has no registry selection to verify.
  private static JsonValue registry(EditorResult.RegistrySelection registry) {
    return switch (registry) {
      case EditorResult.RegistrySelection.Absent _ -> JsonNull.NULL;
      case EditorResult.RegistrySelection.Selected selected -> new JsonString(selected.path());
    };
  }

  /// Uses the same default and list resolution as the worker. Other elements are observed only
  /// through the recorded questions, so changing an unprojected member does not spoil an offer.
  private static JsonObject named(
      EditorResult.Metadata metadata,
      List<EditorResult.Element> elements,
      String target,
      EditorResult.AuthoringCapture authoring) {
    var byName = new LinkedHashMap<String, EditorResult.Element>();
    for (var item : elements) {
      if (!item.component().equals("kernel")) byName.put(item.name(), item);
    }
    var element =
        Optional.ofNullable(byName.get(target))
            .orElseThrow(() -> new IllegalArgumentException("missing element " + target));
    var kind = kind(metadata, element);
    var direct = WorkerProblem.directNames(kind, element).orElseThrow();
    var participants = new LinkedHashMap<String, JsonValue>();
    participants.put(target, participant(kind, element, authoring));
    for (var name : direct) {
      var named = byName.get(name);
      participants.put(
          name,
          named == null ? JsonNull.NULL : participant(kind(metadata, named), named, authoring));
    }
    return new JsonObject(participants);
  }

  /// The declaration is chosen by both component and kind, as for the worker's element.
  private static EditorResult.Kind kind(
      EditorResult.Metadata metadata, EditorResult.Element element) {
    return metadata.kinds().stream()
        .filter(k -> k.component().equals(element.component()) && k.name().equals(element.kind()))
        .findFirst()
        .orElseThrow();
  }

  /// Neither digest identifies the declaration that gives a member its meaning. A choice index can
  /// change while the word stays the same. Effective defaults can also give two spellings the same
  /// digest even though the worker distinguishes them with has().
  private static JsonObject participant(
      EditorResult.Kind kind,
      EditorResult.Element element,
      EditorResult.AuthoringCapture authoring) {
    var written =
        new JsonArray(
            element.members().keySet().stream().sorted().<JsonValue>map(JsonString::new).toList());
    var reads = new LinkedHashMap<String, JsonValue>();
    for (var member : WorkerBinding.digestReads(kind)) {
      var names = kind.named(element, member).map(WorkerBinding::digestNames).orElse(List.of());
      reads.put(
          member, new JsonArray(names.stream().map(name -> digest(authoring, name)).toList()));
    }
    return new JsonObject(
        Map.of(
            "component",
            new JsonString(kind.component()),
            "kind",
            new JsonString(kind.name()),
            "digest",
            digest(authoring, element.name()),
            "written",
            written,
            "reads",
            new JsonObject(reads)));
  }

  /// The binding's named digest covers the member texts and the bytes of the named files.
  private static JsonValue digest(EditorResult.AuthoringCapture authoring, String name) {
    var value = authoring.named().get(name);
    return value == null ? JsonNull.NULL : new JsonString(HexFormat.of().formatHex(value.bytes()));
  }
}
