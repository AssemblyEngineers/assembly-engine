package org.assemblyengine.engine.plan;

import static org.assemblyengine.engine.plan.ActivationDecision.FORMAT;
import static org.assemblyengine.engine.plan.ActivationDecision.INDEX;
import static org.assemblyengine.engine.plan.ActivationDecision.MANIFEST;
import static org.assemblyengine.engine.plan.ActivationDecision.SCOPE;
import static org.assemblyengine.engine.plan.ActivationDecision.SERVER;
import static org.assemblyengine.engine.plan.ActivationDecision.SHARES;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.conversion.evidence.HistoryReads;
import org.assemblyengine.engine.index.IndexReader;
import org.assemblyengine.engine.language.HeaderWriter;
import org.assemblyengine.engine.language.Headers;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.layout.WorldFormat;
import org.assemblyengine.engine.plan.cells.ClaimDesign.Refusal;
import org.assemblyengine.engine.plan.cells.SharedRefresh;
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
  static void check(Path root, ActivationDecision decision, Set<String> remaining, FilesAfter files)
      throws IOException {
    try {
      checkHeader(decision, files.read(decision.header()));
      var format = checkFormat(decision, files.read(FORMAT));
      var existing = OpenedWorld.activationHistory(root, decision.existing(), format);
      if (!existing.world().equals(decision.world())) throw invalid();
      HistoryReads.sharingActivation(
          existing,
          format,
          () -> {
            checkOwnership(existing, decision, remaining, files);
            return null;
          });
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
  private static byte[] checkFormat(ActivationDecision decision, byte[] bytes) throws Refusal {
    var format = WorldFormat.read(bytes, decision.world(), decision.existing());
    var features = format.features();
    if (!features.contains(WorldFormat.SHARED_CLAIMS)) throw invalid();
    var earlier = WorldFormat.withFeatures(bytes, features.subList(0, features.size() - 1));
    if (!Fingerprint.of(earlier).equals(decision.change(FORMAT).before().orElseThrow())) {
      throw invalid();
    }
    return earlier;
  }

  /// Rebuild every companion and head, including the ordered manifest, from the retained history.
  private static void checkOwnership(
      OpenedWorld existing, ActivationDecision decision, Set<String> remaining, FilesAfter files)
      throws IOException {
    var changes = decision.changes();
    var previous = Optional.ofNullable(changes.get(MANIFEST)).flatMap(change -> change.before());
    var replacement =
        previous.isPresent() ? Optional.of(files.read(MANIFEST)) : Optional.<byte[]>empty();
    var removed =
        remaining.contains(SCOPE)
            ? Optional.<Fingerprint>empty()
            : Optional.ofNullable(changes.get(SCOPE)).flatMap(change -> change.before());
    var paths = new TreeSet<String>();
    for (var path : changes.keySet()) {
      if (path.startsWith(INDEX) && !path.equals(SCOPE) && !path.equals(MANIFEST)) {
        paths.add(path.substring(INDEX.length()));
      }
    }
    var installed = new TreeSet<>(paths);
    installed.removeIf(path -> remaining.contains(INDEX + path));
    var activation = new IndexReader.Activation(replacement, previous, installed, removed);
    var inventory = IndexReader.activation(existing, activation);
    if (!(inventory instanceof Reading.Accepted<IndexReader.Inventory> accepted)) throw invalid();
    var checked = accepted.value();
    if (checked.index().exists() != previous.isPresent()) throw invalid();
    var expected =
        SharedRefresh.prepareActivation(
            existing, checked.index(), checked.receipts(), previous.orElse(null));
    if (expected.removeScope() != changes.containsKey(SCOPE)) throw invalid();
    if (previous.isPresent()) paths.add("manifest.json");
    if (!expected.files().keySet().equals(paths)) throw invalid();
    for (var entry : expected.files().entrySet()) {
      if (!Arrays.equals(entry.getValue(), files.read(INDEX + entry.getKey()))) throw invalid();
    }
  }

  private static Refusal invalid() {
    return new Refusal(OpenedWorld.ACTIVATION, "Inconsistent activation evidence.");
  }
}
