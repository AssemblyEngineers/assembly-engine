package org.assemblyengine.engine.store;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.command.PruneRequest;
import org.assemblyengine.engine.command.Pruned;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;

/// Removes the files of the snapshot store that nothing keeps. What prune keeps is what a root
/// reaches. The roots are the snapshot or manifest each plan names, each `--keep` selector and,
/// unless fetches are abandoned, each journal, and a kept manifest reaches the tiles it lists.
/// Every other manifest, and every other file of `.ae/snapshots/` named by a digest, is removed,
/// and so is each journal when fetches are abandoned. A file whose name is no digest is not
/// prune's: a lock file, a registry dump, a temporary file.
///
/// It holds the three exclusive locks of the store before it reads anything, so it never runs
/// beside a fetch or a plan, and it reads no more than it must: manifests as far as their members,
/// journals, and the `manifest.json` of each plan. It reads no tile, and no clock.
public final class SnapshotPruner {
  private static final String EXTENSION = ".json";
  private static final String SNAPSHOTS = StoredKind.SNAPSHOT.directory();
  // The directory the store is in and the three directories prune reads and removes in.
  private static final List<String> STORE_DIRECTORIES =
      List.of(".ae", SNAPSHOTS, ManifestFile.DIRECTORY, FetchJournal.DIRECTORY);
  private static final Pattern DIGEST_NAME = Pattern.compile("[0-9a-f]{64}\\.json");
  private static final Pattern PLAN_ID = Pattern.compile("p-[0-9a-f]{16}");
  private static final Pattern PLAN_SNAPSHOT = Pattern.compile("sha256:([0-9a-f]{64})");

  private final Path site;
  private final PlanLayout plans;

  /// A pruner for the store of the site directory, whose plans are kept as the layout says.
  public SnapshotPruner(Path site, PlanLayout plans) {
    this.site = site;
    this.plans = plans;
  }

  /// What prune has read of the store, filled in the order prune reads it: the files `--keep`
  /// selects, in the order given, then the digests of the manifests and of the journals in
  /// ascending code point order, each with the digests of the tiles it lists, then the digests the
  /// plans name in ascending order of their ids, and last the digests of the stored files in
  /// ascending code point order.
  private static final class Reading {
    final List<SnapshotStore.Selectable> selected = new ArrayList<>();
    final TreeMap<String, List<String>> manifests = new TreeMap<>(CodePointOrder.INSTANCE);
    final TreeMap<String, List<String>> journals = new TreeMap<>(CodePointOrder.INSTANCE);
    final List<String> planned = new ArrayList<>();
    final TreeSet<String> stored = new TreeSet<>(CodePointOrder.INSTANCE);
  }

  /// Prunes the store, or with a dry run only lists what it would remove. Refuses and removes
  /// nothing when a lock of the store is held by a running command, when a `--keep` selector names
  /// no file or several, or when a manifest, a journal or a plan cannot be read; the first of these
  /// in that order is the finding. A store that is reached through a symbolic link, as `.ae` or any
  /// directory it holds is, is refused before any lock is tried: the files behind a link may be the
  /// files another site's plans name, and a prune of the site that owns them cannot see those
  /// plans. A share made with a bind mount is not seen.
  public Outcome<Pruned> prune(PruneRequest request) throws EngineIoException {
    Optional<Finding> linked = linkedStore();
    if (linked.isPresent()) {
      return new Outcome.Refused<>(List.of(linked.orElseThrow()));
    }

    return switch (StoreLocks.prune(site)) {
      case Outcome.Refused<StoreLocks.Prune> refused -> refused.refusedAs();
      case Outcome.Done<StoreLocks.Prune>(var locks) -> {
        try (locks) {
          yield locks.keeping(pruneLocked(request));
        }
      }
    };
  }

  /// The finding for the first of `.ae` and the three directories of the store, in that order, that
  /// is a symbolic link. A link is judged as it stands, never followed.
  private Optional<Finding> linkedStore() {
    for (String directory : STORE_DIRECTORIES) {
      if (Files.isSymbolicLink(site.resolve(directory))) {
        return Optional.of(StoredFindings.storeIsLink(directory));
      }
    }
    return Optional.empty();
  }

  /// Prunes with the locks of the store held.
  private Outcome<Pruned> pruneLocked(PruneRequest request) throws EngineIoException {
    var reading = new Reading();
    Optional<Finding> stop = select(request.keep(), reading);
    if (stop.isEmpty()) {
      stop = readManifests(reading);
    }
    if (stop.isEmpty()) {
      stop = readJournals(reading);
    }
    if (stop.isEmpty()) {
      stop = readPlans(reading);
    }
    if (stop.isPresent()) {
      return new Outcome.Refused<>(List.of(stop.orElseThrow()));
    }

    for (String name : files(SNAPSHOTS)) {
      reading.stored.add(digest(name));
    }
    return new Outcome.Done<>(removal(reading, request));
  }

  /// Finds the one file each `--keep` selector names in either directory, or the finding for the
  /// first that names none or several. A name counts for the selector whatever it is, so two names
  /// that share a prefix are ambiguous, but the one name of a directory, of a link to a directory
  /// or of a link to nothing is no file that can be kept, and names none.
  private Optional<Finding> select(List<DigestPrefix> keeps, Reading reading)
      throws EngineIoException {
    var store = new SnapshotStore(site);
    for (DigestPrefix keep : keeps) {
      List<SnapshotStore.Selectable> named = store.selectable(keep);
      if (named.size() > 1) {
        return Optional.of(StoredFindings.absent(keep.digits(), Cause.AMBIGUOUS));
      }
      if (named.isEmpty() || !Files.isRegularFile(path(named.getFirst()))) {
        return Optional.of(StoredFindings.absent(keep.digits(), Cause.UNKNOWN));
      }
      reading.selected.add(named.getFirst());
    }
    return Optional.empty();
  }

  /// The path of a file a selector named.
  private Path path(SnapshotStore.Selectable file) {
    return site.resolve(file.directory()).resolve(file.fileName());
  }

  /// Reads each manifest of `.ae/manifests/` as far as its members, or gives the finding for the
  /// first that is refused by its name, its form or its members.
  private Optional<Finding> readManifests(Reading reading) throws EngineIoException {
    for (String name : files(ManifestFile.DIRECTORY)) {
      String digest = digest(name);
      byte[] bytes = read(ManifestFile.DIRECTORY, name);
      switch (ManifestFile.tileDigests(name, bytes, digest)) {
        case Outcome.Refused<List<String>>(var findings) -> {
          return Optional.of(findings.getFirst());
        }
        case Outcome.Done<List<String>>(var tiles) -> reading.manifests.put(digest, tiles);
      }
    }
    return Optional.empty();
  }

  /// Reads each journal of `.ae/fetches/`, or gives the finding for the first that is no journal.
  private Optional<Finding> readJournals(Reading reading) throws EngineIoException {
    for (String name : files(FetchJournal.DIRECTORY)) {
      String digest = digest(name);
      Optional<FetchJournal.Journal> journal =
          FetchJournal.read(read(FetchJournal.DIRECTORY, name));
      if (journal.isEmpty()) {
        String path = FetchJournal.DIRECTORY + "/" + name;
        return Optional.of(StoredFindings.unreadable(Cause.JOURNAL_UNREADABLE, digest, path));
      }
      List<String> stored =
          journal.orElseThrow().stored().stream().map(FetchJournal.Stored::digest).toList();
      reading.journals.put(digest, stored);
    }
    return Optional.empty();
  }

  /// Reads the snapshot each plan names, or gives the finding for the first plan whose
  /// `manifest.json` does not name one.
  private Optional<Finding> readPlans(Reading reading) throws EngineIoException {
    for (String id : planIds()) {
      String path = plans.manifestPath(id);
      Matcher snapshot = PLAN_SNAPSHOT.matcher(snapshotOf(path));
      if (!snapshot.matches()) {
        return Optional.of(StoredFindings.unreadable(Cause.PLAN_UNREADABLE, id, path));
      }
      reading.planned.add(snapshot.group(1));
    }
    return Optional.empty();
  }

  /// Works out what the roots reach and removes the rest, or with a dry run only lists it.
  private Pruned removal(Reading reading, PruneRequest request) throws EngineIoException {
    var keptManifests = new TreeSet<String>(CodePointOrder.INSTANCE);
    var kept = new TreeSet<String>(CodePointOrder.INSTANCE);
    for (SnapshotStore.Selectable keep : reading.selected) {
      String digest = digest(keep.fileName());
      if (keep.directory().equals(ManifestFile.DIRECTORY)) {
        keepManifest(digest, reading, keptManifests, kept);
      } else {
        keepFile(digest, reading, kept);
      }
    }
    for (String digest : reading.planned) {
      if (reading.manifests.containsKey(digest)) {
        keepManifest(digest, reading, keptManifests, kept);
      } else {
        keepFile(digest, reading, kept);
      }
    }
    if (!request.abandonFetches()) {
      reading.journals.values().forEach(kept::addAll);
    }

    List<Pruned.File> removed = unreached(reading, request, keptManifests, kept);
    if (!request.dryRun()) {
      for (Pruned.File file : removed) {
        remove(file);
      }
    }
    return new Pruned(request.dryRun(), removed);
  }

  /// Keeps a manifest and the tiles it lists.
  private static void keepManifest(
      String digest, Reading reading, Set<String> keptManifests, Set<String> kept) {
    if (reading.manifests.containsKey(digest)) {
      keptManifests.add(digest);
      kept.addAll(reading.manifests.get(digest));
    }
  }

  /// Keeps a file of the store. A plan that names a file the store lacks keeps nothing.
  private static void keepFile(String digest, Reading reading, Set<String> kept) {
    if (reading.stored.contains(digest)) {
      kept.add(digest);
    }
  }

  /// The files no root reaches, in the order prune removes them: the manifests, then the journals
  /// when fetches are abandoned, then the files of the store, each kind in ascending digest order.
  private static List<Pruned.File> unreached(
      Reading reading, PruneRequest request, Set<String> keptManifests, Set<String> kept) {
    var removed = new ArrayList<Pruned.File>();
    for (String digest : reading.manifests.keySet()) {
      if (!keptManifests.contains(digest)) {
        removed.add(new Pruned.File(Pruned.Kind.MANIFEST, digest));
      }
    }
    if (request.abandonFetches()) {
      for (String digest : reading.journals.keySet()) {
        removed.add(new Pruned.File(Pruned.Kind.JOURNAL, digest));
      }
    }
    for (String digest : reading.stored) {
      if (!kept.contains(digest)) {
        removed.add(new Pruned.File(Pruned.Kind.SNAPSHOT, digest));
      }
    }
    return removed;
  }

  /// The names of the files of a directory named by a digest and `.json`, in code point order. Any
  /// other entry is not prune's, and neither is a directory of that name.
  private List<String> files(String directory) throws EngineIoException {
    Path listed = site.resolve(directory);
    if (!Files.isDirectory(listed)) {
      return List.of();
    }

    try (Stream<Path> entries = Files.list(listed)) {
      return entries
          .filter(Files::isRegularFile)
          .map(entry -> entry.getFileName().toString())
          .filter(name -> DIGEST_NAME.matcher(name).matches())
          .sorted(CodePointOrder.INSTANCE)
          .toList();
    } catch (IOException e) {
      throw new EngineIoException(directory, "listing the directory", e);
    }
  }

  /// The ids of the entries of `.ae/plans/` named by a plan id, in code point order. A scratch
  /// directory of a killed plan, or any other name, is not a plan.
  private List<String> planIds() throws EngineIoException {
    Path listed = site.resolve(plans.directory());
    if (!Files.isDirectory(listed)) {
      return List.of();
    }

    try (Stream<Path> entries = Files.list(listed)) {
      return entries
          .map(entry -> entry.getFileName().toString())
          .filter(name -> PLAN_ID.matcher(name).matches())
          .sorted(CodePointOrder.INSTANCE)
          .toList();
    } catch (IOException e) {
      throw new EngineIoException(plans.directory(), "listing the directory", e);
    }
  }

  /// The `info.snapshot` of a plan's `manifest.json` when it is there, a JSON value in any layout
  /// and holds a string, and otherwise the empty string, which no snapshot is.
  private String snapshotOf(String path) throws EngineIoException {
    Path file = site.resolve(path);
    if (!Files.isRegularFile(file)) {
      return "";
    }

    byte[] bytes;
    try {
      bytes = Files.readAllBytes(file);
    } catch (IOException e) {
      throw new EngineIoException(path, "reading the file", e);
    }

    if (CanonicalJson.readValue(bytes) instanceof ReadResult.Accepted(var value)
        && value instanceof JsonObject root
        && root.members().get("info") instanceof JsonObject info
        && info.members().get("snapshot") instanceof JsonString snapshot) {
      return snapshot.value();
    }
    return "";
  }

  /// The bytes of a file of a directory of the site, named by its path when the read fails.
  private byte[] read(String directory, String name) throws EngineIoException {
    String path = directory + "/" + name;
    try {
      return Files.readAllBytes(site.resolve(path));
    } catch (IOException e) {
      throw new EngineIoException(path, "reading the file", e);
    }
  }

  /// Removes a file, or finds it already gone.
  private void remove(Pruned.File file) throws EngineIoException {
    String directory =
        switch (file.kind()) {
          case MANIFEST -> ManifestFile.DIRECTORY;
          case JOURNAL -> FetchJournal.DIRECTORY;
          case SNAPSHOT -> SNAPSHOTS;
        };
    String path = directory + "/" + file.digest() + EXTENSION;
    try {
      Files.deleteIfExists(site.resolve(path));
    } catch (IOException e) {
      throw new EngineIoException(path, "removing the file", e);
    }
  }

  private static String digest(String fileName) {
    return fileName.substring(0, fileName.length() - EXTENSION.length());
  }
}
