package org.assemblyengine.engine.plan;

import static org.assemblyengine.engine.plan.ActivationDecision.FORMAT;
import static org.assemblyengine.engine.plan.ActivationDecision.INDEX;
import static org.assemblyengine.engine.plan.ActivationDecision.MANIFEST;
import static org.assemblyengine.engine.plan.ActivationDecision.SCOPE;
import static org.assemblyengine.engine.plan.ActivationDecision.SERVER;
import static org.assemblyengine.engine.plan.ActivationDecision.SHARES;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.language.HeaderWriter;
import org.assemblyengine.engine.language.Headers;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.layout.WorldFormat;
import org.assemblyengine.engine.plan.cells.ClaimDesign.Refusal;
import org.assemblyengine.engine.reader.Reading;

/// The decision binds bytes. Also check the relationships between the files before any move.
final class ActivationEvidence {
  private ActivationEvidence() {}

  /// A checked source or its already installed target.
  interface FilesAfter {
    /// Read the exact bytes that will remain after replay.
    byte[] read(String path) throws IOException;
  }

  /// Check the existing headers and the complete new protection pair together.
  static void check(Path root, ActivationDecision decision, FilesAfter files) throws IOException {
    try {
      var world =
          Headers.world(OpenedWorld.WORLD, Files.readAllBytes(root.resolve(OpenedWorld.WORLD)));
      if (!world.name().equals(decision.world()) || !world.yields().isEmpty()) throw invalid();
      var oldPath = decision.existing() + "/assembly.ae";
      var existing = Headers.assembly(oldPath, Files.readAllBytes(root.resolve(oldPath)));
      if (!existing.name().equals(decision.existing())) throw invalid();
      checkHeader(decision, files.read(decision.header()));
      var format = checkFormat(decision, files.read(FORMAT));
      checkOwnership(decision, format, files);
      var record = ProtectionShareFile.read(decision.world(), files.read(SHARES));
      if (!(record instanceof Reading.Accepted<ProtectionShares> accepted)
          || !accepted.value().shares().keySet().equals(Set.of(decision.existing()))
          || !Objects.requireNonNull(accepted.value().shares().get(decision.existing()))
              .dimension()
              .equals(existing.dimension())
          || !Arrays.equals(
              ProtectionShareFile.serverBytes(accepted.value()), files.read(SERVER))) {
        throw invalid();
      }
    } catch (IllegalArgumentException invalid) {
      throw invalid();
    }
  }

  /// Require the same canonical spelling as creation, including the directory name.
  private static void checkHeader(ActivationDecision decision, byte[] bytes) throws IOException {
    var path = decision.header();
    var header = Headers.assembly(path, bytes);
    var canonical =
        HeaderWriter.canonical(
            path, HeaderWriter.assembly(header.name(), header.dimension(), header.bounds()));
    if (!decision.added().equals(header.name()) || !Arrays.equals(bytes, canonical))
      throw invalid();
  }

  /// Reconstruct the earlier declaration even after its target has been replaced.
  private static WorldFormat checkFormat(ActivationDecision decision, byte[] bytes) throws Refusal {
    var format = WorldFormat.read(bytes, decision.world(), decision.existing());
    var features = format.features();
    if (!features.contains(WorldFormat.SHARED_CLAIMS)) throw invalid();
    var earlier = WorldFormat.withFeatures(bytes, features.subList(0, features.size() - 1));
    if (!Fingerprint.of(earlier).equals(decision.change(FORMAT).before().orElseThrow())) {
      throw invalid();
    }
    return format;
  }

  /// Scope removal belongs only to an imported manifest. Its replacement names every companion.
  private static void checkOwnership(
      ActivationDecision decision, WorldFormat format, FilesAfter files) throws IOException {
    var changes = decision.changes();
    if (!changes.containsKey(MANIFEST)) return;
    var imported = format.legacyHistory().flatMap(history -> history.manifest());
    var previous = decision.change(MANIFEST).before().orElseThrow();
    if (imported.equals(Optional.of(previous.text())) != changes.containsKey(SCOPE)) {
      throw invalid();
    }
    var companions = new TreeMap<String, JsonValue>();
    changes.forEach((path, change) -> {
      if (path.startsWith(INDEX) && !path.equals(SCOPE) && !path.equals(MANIFEST)) {
        companions.put(
            path.substring(INDEX.length()), new JsonString(change.after().orElseThrow().text()));
      }
    });
    var manifest = object(files.read(MANIFEST));
    if (!new JsonObject(companions).equals(manifest.members().get("claims"))
        || !Objects.equals(
            object(files.read(FORMAT)).members().get("features"),
            manifest.members().get("features"))) {
      throw invalid();
    }
  }

  private static JsonObject object(byte[] bytes) throws Refusal {
    if (CanonicalJson.read(bytes) instanceof ReadResult.Accepted accepted
        && accepted.value() instanceof JsonObject object) return object;
    throw invalid();
  }

  private static Refusal invalid() {
    return new Refusal(OpenedWorld.ACTIVATION, "Inconsistent activation evidence.");
  }
}
