package org.assemblyengine.engine.plan;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.DigestPrefix;
import org.assemblyengine.engine.core.EditorInputs;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.StoredResolution;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.store.SnapshotLoad;
import org.assemblyengine.engine.store.SnapshotStore;
import org.assemblyengine.engine.store.StoreReader;
import org.assemblyengine.engine.store.StoredFile;
import org.assemblyengine.engine.store.StoredFindings;
import org.assemblyengine.engine.store.StoredKind;
import org.assemblyengine.sync.protocol.Parsed;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.world.snapshot.SnapshotTiles;

/// Reads the snapshot and the stored registry dump a plan is compiled against, each by a prefix of
/// its digest. It reads only the site's `.ae/snapshots/`, `.ae/manifests/` and `.ae/registry/` and
/// contacts no server. A prefix that names no stored file, or several, or a file the store refuses,
/// gives a finding and no input.
final class StoredInputs {
  /// Both stored files are accepted.
  ///
  /// @param snapshotDigest the selected stored snapshot's or manifest's digest, whose `sha256:`
  ///   form is `info.snapshot`
  /// @param snapshot what the stored snapshot holds, or the manifest with its tiles
  /// @param snapshotLoad the selected snapshot file, with its path and bytes
  /// @param registryFile the stored registry dump, whose bytes `registry.json` copies
  /// @param registry what the stored registry dump holds
  record Loaded(
      String snapshotDigest,
      SnapshotTiles snapshot,
      SnapshotLoad snapshotLoad,
      StoredFile registryFile,
      Registry registry) {}

  /// A stored registry dump the reader accepted.
  record RegistryInput(StoredFile file, Registry registry) {}

  /// Each selected stored file read on its own, so that one that cannot be used leaves the other
  /// usable. An empty member is a file nobody selected.
  ///
  /// @param snapshot the selected snapshot's selector and what reading it gave
  /// @param registry the selected registry dump's selector and what reading it gave
  record Selection(
      Optional<Selected<SnapshotLoad>> snapshot, Optional<Selected<RegistryInput>> registry) {
    /// Both stored files, when both are selected and both were read.
    Optional<Loaded> loaded() {
      if (snapshot.orElse(null)
              instanceof Selected<SnapshotLoad>(var _, Outcome.Done<SnapshotLoad> s)
          && registry.orElse(null)
              instanceof Selected<RegistryInput>(var _, Outcome.Done<RegistryInput> r)) {
        SnapshotLoad load = s.value();
        return Optional.of(
            new Loaded(
                load.digest(), load.snapshot(), load, r.value().file(), r.value().registry()));
      }
      return Optional.empty();
    }

    /// The registry dump, when it is selected and was read.
    Optional<RegistryInput> registryInput() {
      return registry.flatMap(selected ->
          selected.outcome() instanceof Outcome.Done<RegistryInput> done
              ? Optional.of(done.value())
              : Optional.empty());
    }

    /// The findings of the selected files that could not be read, the snapshot's first.
    List<Finding> findings() {
      var findings = new ArrayList<Finding>();
      snapshot.ifPresent(selected -> findings.addAll(refusals(selected.outcome())));
      registry.ifPresent(selected -> findings.addAll(refusals(selected.outcome())));
      return List.copyOf(findings);
    }

    private static List<Finding> refusals(Outcome<?> outcome) {
      return outcome instanceof Outcome.Refused<?> refused ? refused.findings() : List.of();
    }
  }

  /// A selector and what reading the stored file it names gave.
  record Selected<T>(DigestPrefix selector, Outcome<T> outcome) {}

  private final SnapshotStore store;

  private StoredInputs(SnapshotStore store) {
    this.store = store;
  }

  /// Judges a selector by the rules `ae plan` reads its stored file by, listing the files that
  /// share the prefix so that an ambiguous selector can be shown with its choices.
  static StoredResolution resolve(Path site, StoredKind kind, DigestPrefix selector)
      throws EngineIoException {
    var store = new SnapshotStore(site);
    var inputs = new StoredInputs(store);
    Outcome<StoredResolution.Resolved> read =
        switch (kind) {
          case SNAPSHOT ->
              switch (inputs.snapshot(selector)) {
                case Outcome.Done<SnapshotLoad> done ->
                    new Outcome.Done<>(
                        new StoredResolution.Resolved(done.value().digest(), done.value().path()));
                case Outcome.Refused<SnapshotLoad> refused -> refused.refusedAs();
              };
          case REGISTRY ->
              switch (inputs.registry(selector)) {
                case Outcome.Done<RegistryInput> done -> {
                  String digest = done.value().file().fileName().replaceFirst("\\.json$", "");
                  yield new Outcome.Done<>(
                      new StoredResolution.Resolved(digest, kind.path(digest)));
                }
                case Outcome.Refused<RegistryInput> refused -> refused.refusedAs();
              };
        };

    return switch (read) {
      case Outcome.Done<StoredResolution.Resolved> done -> done.value();
      case Outcome.Refused<StoredResolution.Resolved> refused ->
          new StoredResolution.Rejected(
              refused.findings().getFirst().cause(),
              kind == StoredKind.SNAPSHOT
                  ? store.snapshotCandidates(selector)
                  : candidates(site, kind, selector));
    };
  }

  /// The digests of the stored registry dumps whose names start with the prefix.
  private static List<String> candidates(Path site, StoredKind kind, DigestPrefix selector)
      throws EngineIoException {
    Path directory = site.resolve(kind.directory());
    if (!Files.isDirectory(directory)) return List.of();
    try (Stream<Path> entries = Files.list(directory)) {
      return entries
          .map(entry -> entry.getFileName().toString())
          .filter(name -> name.startsWith(selector.digits()) && name.endsWith(".json"))
          .map(name -> name.substring(0, name.length() - ".json".length()))
          .sorted(CodePointOrder.INSTANCE)
          .toList();
    } catch (IOException e) {
      throw new EngineIoException(kind.directory(), "listing the directory", e);
    }
  }

  /// Reads each selected stored file independently of the other.
  static Selection select(SnapshotStore store, EditorInputs selected) throws EngineIoException {
    var inputs = new StoredInputs(store);
    Optional<Selected<SnapshotLoad>> snapshot = Optional.empty();
    if (selected.snapshot().isPresent()) {
      DigestPrefix name = selected.snapshot().orElseThrow();
      snapshot = Optional.of(new Selected<>(name, inputs.snapshot(name)));
    }

    Optional<Selected<RegistryInput>> registry = Optional.empty();
    if (selected.registry().isPresent()) {
      DigestPrefix name = selected.registry().orElseThrow();
      registry = Optional.of(new Selected<>(name, inputs.registry(name)));
    }
    return new Selection(snapshot, registry);
  }

  /// Reads the snapshot and the registry dump the prefixes name.
  static Outcome<Loaded> load(SnapshotStore store, DigestPrefix snapshot, DigestPrefix registry)
      throws EngineIoException {
    var inputs = new StoredInputs(store);
    Outcome<SnapshotLoad> readSnapshot = inputs.snapshot(snapshot);
    Outcome<RegistryInput> readRegistry = inputs.registry(registry);

    return switch (readSnapshot) {
      case Outcome.Done<SnapshotLoad> snapshotDone ->
          switch (readRegistry) {
            case Outcome.Done<RegistryInput> registryDone -> {
              SnapshotLoad loaded = snapshotDone.value();
              RegistryInput input = registryDone.value();

              yield new Outcome.Done<>(
                  new Loaded(
                      loaded.digest(), loaded.snapshot(), loaded, input.file(), input.registry()));
            }
            case Outcome.Refused<RegistryInput> refused -> refused.refusedAs();
          };
      case Outcome.Refused<SnapshotLoad> snapshotRefused ->
          switch (readRegistry) {
            case Outcome.Done<RegistryInput> _ -> snapshotRefused.refusedAs();
            case Outcome.Refused<RegistryInput> registryRefused -> {
              var findings = new ArrayList<Finding>(snapshotRefused.findings());
              findings.addAll(registryRefused.findings());

              yield new Outcome.Refused<>(findings);
            }
          };
    };
  }

  /// The stored snapshot the prefix names, or a finding and nothing.
  private Outcome<SnapshotLoad> snapshot(DigestPrefix name) throws EngineIoException {
    return store.loadSnapshot(name);
  }

  /// The stored registry dump the prefix names, or a finding and nothing.
  private Outcome<RegistryInput> registry(DigestPrefix name) throws EngineIoException {
    return switch (store.open(StoredKind.REGISTRY, name)) {
      case Outcome.Refused<StoredFile> refused -> refused.refusedAs();
      case Outcome.Done<StoredFile> found -> readRegistry(name, found.value());
    };
  }

  /// The registry dump a found file holds, if the reader accepts it. The reader checks the schema,
  /// and the protocol's model the rules a schema cannot state, so a refusal by either is a file
  /// that does not match its members.
  private Outcome<RegistryInput> readRegistry(DigestPrefix name, StoredFile found) {
    Reading<String> reading =
        StoreReader.read(StoredKind.REGISTRY, found.fileName(), found.bytes());

    if (reading instanceof Reading.Refused<String> refused) {
      return new Outcome.Refused<>(
          List.of(
              StoredFindings.refused(
                  StoredKind.REGISTRY, found, name.digits(), refused.refusal())));
    }

    return switch (Registry.read(found.bytes())) {
      case Parsed.Accepted<Registry> accepted ->
          new Outcome.Done<>(new RegistryInput(found, accepted.value()));
      case Parsed.Invalid<Registry> _ ->
          new Outcome.Refused<>(
              List.of(StoredFindings.invalidMembers(StoredKind.REGISTRY, found, name.digits())));
    };
  }
}
