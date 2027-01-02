package org.assemblyengine.engine.plan.cells;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.editor.EditorResult.Input;
import org.assemblyengine.engine.language.SolvedFiles.Entry;
import org.assemblyengine.engine.plan.cells.ClaimDesign.Inputs;
import org.assemblyengine.engine.plan.cells.ClaimDesign.Refusal;
import org.assemblyengine.engine.plan.cells.CoverageProof.Identity;

/// Fingerprint the observed inventory, including missing inputs and reserved entries. Identical
/// bytes at different paths or under different kinds have different meanings to a compile.
final class ClaimInventory {
  private static final Set<String> KINDS =
      Set.of("design", "data", "lock", "jar", "snapshot", "registry");
  private static final Comparator<Input> ORDER =
      Comparator.comparing(Input::kind, CodePointOrder.INSTANCE)
          .thenComparing(Input::path, CodePointOrder.INSTANCE);

  private ClaimInventory() {}

  /// Sorting lets a fresh inventory use a different traversal order without changing the proof.
  static JsonObject evidence(Identity plan, String assembly, Inputs inputs) throws Refusal {
    var files = inputs.files().stream().sorted(ORDER).toList();
    var reserved =
        inputs.reserved().stream()
            .sorted(Comparator.comparing(Entry::path, CodePointOrder.INSTANCE))
            .toList();
    checkFiles(plan, assembly, files);
    String previous = "";
    for (var entry : reserved) {
      if (entry.path().isEmpty() || entry.path().equals(previous)) {
        throw plan.invalid(assembly + " has an invalid reserved entry " + entry.path());
      }
      previous = entry.path();
    }
    var inventory = inventory(files, reserved);
    var missing =
        files.stream()
            .filter(input -> input.kind().equals("data") && input.digest().isEmpty())
            .map(Input::path)
            .toList();
    return new JsonObject(
        Map.of(
            "fingerprint", RecipeJson.string(Fingerprint.of(inventory).text()),
            "absent_data", RecipeJson.array(missing, RecipeJson::string)));
  }

  /// Activation uses the same complete inventory, including the exact stored inputs.
  static Fingerprint fingerprint(Inputs inputs) {
    var files = inputs.files().stream().sorted(ORDER).toList();
    var reserved =
        inputs.reserved().stream()
            .sorted(Comparator.comparing(Entry::path, CodePointOrder.INSTANCE))
            .toList();
    return Fingerprint.of(inventory(files, reserved));
  }

  /// Use the same representation for coverage and activation.
  private static JsonObject inventory(List<Input> files, List<Entry> reserved) {
    return new JsonObject(
        Map.of(
            "files", RecipeJson.array(files, ClaimInventory::file),
            "reserved", RecipeJson.array(reserved, ClaimInventory::reserved)));
  }

  /// Require the observations common to every complete capture, even when all designs are empty.
  private static void checkFiles(Identity plan, String assembly, List<Input> files) throws Refusal {
    var required =
        new TreeSet<>(
            Set.of(
                "design:world.ae",
                "design:" + assembly + "/assembly.ae",
                "data:.ae-world/bindings/" + assembly + ".json",
                "lock:world.lock",
                "snapshot",
                "registry"));
    String previous = "";
    for (var input : files) {
      var kind = input.kind();
      var key = kind + ":" + input.path();
      if (!KINDS.contains(kind) || input.path().isEmpty() || previous.equals(key)) {
        throw plan.invalid(assembly + " has an invalid input " + key);
      }
      previous = key;
      checkDigest(plan, assembly, input);
      if (kind.equals("registry") || kind.equals("snapshot")) {
        var expected = kind.equals("registry") ? plan.registry() : plan.snapshot();
        if (!required.remove(kind) || !input.digest().equals(Optional.of(expected.digits()))) {
          throw plan.invalid(assembly + " has a different " + kind);
        }
      } else if (input.digest().isPresent() || kind.equals("lock") || kind.equals("data")) {
        required.remove(key);
      }
    }
    if (!required.isEmpty()) throw plan.invalid(assembly + " lacks " + required.first());
  }

  /// Captures hold bare digits, while the inventory uses canonical fingerprints.
  private static void checkDigest(Identity plan, String assembly, Input input) throws Refusal {
    if (input.digest().isPresent()
        && Fingerprint.parse("sha256:" + input.digest().orElseThrow()).isEmpty()) {
      throw plan.invalid(assembly + " has an invalid fingerprint for " + input.path());
    }
  }

  /// Retain absent files as explicit nulls.
  private static JsonValue file(Input input) {
    JsonValue digest =
        input.digest().isEmpty()
            ? JsonNull.NULL
            : RecipeJson.string("sha256:" + input.digest().orElseThrow());
    return new JsonArray(
        List.of(RecipeJson.string(input.kind()), RecipeJson.string(input.path()), digest));
  }

  /// A nonregular entry also participates in the proof.
  private static JsonValue reserved(Entry entry) {
    return new JsonArray(
        List.of(
            RecipeJson.string(entry.path()),
            entry.regular() ? JsonBoolean.TRUE : JsonBoolean.FALSE,
            RecipeJson.string(entry.requiredSpelling())));
  }
}
