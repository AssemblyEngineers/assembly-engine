package org.assemblyengine.engine.plan;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.conversion.evidence.HistoryReads;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.FindingCells;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.history.PendingOperation;
import org.assemblyengine.engine.index.IndexFiles;
import org.assemblyengine.engine.index.IndexReader;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.language.SiteDirectory;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.plan.cells.ClaimDesign.Refusal;
import org.assemblyengine.engine.plan.cells.SharedCells;
import org.assemblyengine.engine.plan.directory.PlanPaths;
import org.assemblyengine.engine.plan.directory.PlanReader;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.store.FileDurability;
import org.assemblyengine.engine.store.StoreLocks;
import org.jspecify.annotations.Nullable;

/// The caller holds the world lock before taking the publication lock. The forced marker commits
/// the whole comparison. Readers refuse while it exists. Recovery checks the decision and all files
/// before consuming any remaining sources, with a new plan directory installed last.
public final class SharedPublication {
  /// Whether the directory already exists and must be retained.
  enum Operation {
    INSTALL,
    RENEW
  }

  static final String PENDING = PlanPaths.SHARED_PENDING;

  /// Settlement selects a world, not the assembly that happened to invoke the command. Reopen under
  /// the world lock before taking the publication lock, without pinning any snapshot.
  public static Outcome<Boolean> settle(OpenedWorld opened) throws EngineIoException {
    OpenedWorld.requireSharedPublication(opened);
    try (var _ = IndexFiles.planningLock(opened)) {
      var world = reopen(opened).getFirst();
      var publication = new SharedPublication(world, FileDurability.SYSTEM);
      var competing = PendingOperation.competingWithPublication(world);
      if (competing.isPresent()) {
        throw new Refusal(
            competing.get().path(), "Another operation is pending beside the shared publication.");
      }
      if (!present(publication.marker)) return new Outcome.Done<>(false);
      try (var _ = StoreLocks.recoverSharedPublication(world)) {
        // A committed publication can outlive the history it was checked against.
        SharedHistory.read(world).verify();
        publication.recover();
      }
      return new Outcome.Done<>(true);
    } catch (Refusal invalid) {
      if (invalid.path().isPresent()) {
        return refused(invalid.path().orElseThrow(), invalid.reason());
      }
      return refused(IndexReader.directory(opened), invalid.reason());
    } catch (PendingOperation.InvalidReceipt invalid) {
      return refused(invalid.path(), invalid.reason());
    } catch (WorldView.Invalid invalid) {
      return refused(invalid.path(), Objects.requireNonNull(invalid.getMessage()));
    } catch (EngineIoException failure) {
      throw failure;
    } catch (IOException failure) {
      throw new EngineIoException(PENDING, "recovering the shared publication", failure);
    }
  }

  /// Revalidate the world identity and feature declaration after waiting for the lock.
  static List<OpenedWorld> reopen(OpenedWorld opened) throws IOException {
    var views = OpenedWorld.readAll(opened.root());
    requireSameWorld(opened, views.getFirst());
    return views;
  }

  /// A retained view identifies the world and the operation its feature list permits.
  static void requireSameWorld(OpenedWorld opened, OpenedWorld current) throws Refusal {
    if (!current.world().equals(opened.world()) || !current.features().equals(opened.features())) {
      throw new Refusal(OpenedWorld.WORLD, "The world changed. Reopen it before publication.");
    }
  }

  /// Preview and confirmation share the same checked inputs. Neither trusts an inventory from
  /// before the lock wait, including the assembly that originally opened the world.
  interface CheckedWork<T> {
    /// Use only the checked record and current inventory.
    T run(ProtectionShares record, List<OpenedWorld> views) throws IOException;
  }

  /// Only confirmation may create the persistent writer locks.
  enum Mode {
    PREVIEW,
    CONFIRM
  }

  /// Reject competing operations before examining or staging a change.
  <T> T withCheckedLocks(Mode mode, CheckedWork<T> work) throws IOException {
    OpenedWorld.requireSharedPublication(world);
    boolean preview = mode == Mode.PREVIEW;
    // A first writer creates persistent locks. Discard a preview if either appeared during a read
    // that could not take that lock.
    var indexLock = world.root().resolve(IndexReader.directory(world)).resolve("lock");
    boolean missingIndex = preview && !present(indexLock);
    boolean missingPublication = preview && StoreLocks.publicationLockAbsent(world);
    try (var _ = preview ? IndexFiles.previewActivation(world) : IndexFiles.planningLock(world)) {
      // A pending decision requires its original lock file. A writer could recreate a missing one.
      settledViews();
      try (var _ = checkedPublicationLock(mode)) {
        // Even an empty imported history depends on the inventory and archive checked for pending
        // work. Keep that final scan and the ownership replay in the same comparison.
        var result =
            HistoryReads.sharing(
                world,
                () -> {
                  var views = settledViews();
                  return work.run(read(), views);
                });
        if ((missingIndex && present(indexLock))
            || (missingPublication && !StoreLocks.publicationLockAbsent(world))) {
          throw new Refusal("A writer started during the preview. Run the preview again.");
        }
        return result;
      }
    }
  }

  private StoreLocks.@Nullable Publication checkedPublicationLock(Mode mode)
      throws EngineIoException {
    if (mode == Mode.CONFIRM) return StoreLocks.sharedPublication(world);
    return StoreLocks.publicationLockAbsent(world) ? null : StoreLocks.readPublication(world);
  }

  static Set<String> names(List<OpenedWorld> views) {
    return Set.copyOf(views.stream().map(OpenedWorld::assembly).toList());
  }

  /// Recheck the world and pending work on both sides of the publication lock wait.
  private List<OpenedWorld> settledViews() throws IOException {
    var views = reopen(world);
    var pending = PendingOperation.readAll(views);
    if (pending.isPresent()) {
      throw new Refusal(pending.get().path(), "Run ae world settle before changing the world.");
    }
    return views;
  }

  /// Report the uncovered boxes for this assembly without changing either protection file.
  Reading<ProtectionShares.Removal> previewRemoval(String assembly) throws IOException {
    return withCheckedLocks(
        Mode.PREVIEW, (record, views) -> record.previewRemoval(assembly, names(views)));
  }

  /// Repeat the preview under both locks before staging the named change.
  Reading<ProtectionShares> confirmRemoval(ProtectionShares.Removal preview, String confirmed)
      throws IOException {
    return withCheckedLocks(
        Mode.CONFIRM, (before, views) -> confirmRemoval(before, names(views), preview, confirmed));
  }

  /// The caller holds both locks through the final record check and durable decision.
  Reading<ProtectionShares> confirmRemoval(
      ProtectionShares before,
      Set<String> present,
      ProtectionShares.Removal preview,
      String confirmed)
      throws IOException {
    var result = before.remove(preview, confirmed, present);
    if (result instanceof Reading.Accepted<ProtectionShares> accepted) {
      prepare();
      var record = stageProtections(accepted.value());
      commit(
          new SharedDecision.Removal(
              confirmed,
              preview.record(),
              Fingerprint.of(ProtectionShareFile.serverBytes(before)),
              record));
    }
    return result;
  }

  /// Place the finding at the evidence that failed its check, even when it is a staged file.
  static Outcome<Boolean> refused(String path, String reason) {
    return new Outcome.Refused<>(
        List.of(
            new Finding.Named(
                Code.SHARED_EVIDENCE,
                Cause.INVALID_RECORD,
                new Place.WholeFile(path),
                path,
                FindingCells.NONE,
                reason + " After correcting the problem, run ae world settle.")));
  }

  private final OpenedWorld world;
  private final FileDurability durability;
  private final PlanPublication publication;
  private final Path store;
  private final Path plans;
  private final Path shares;
  private final Path server;
  private final Path marker;
  private final Path nextMarker;
  private final Path nextShares;
  private final Path nextServer;
  private final Path nextProof;

  /// Keep staged sources beside their targets for atomic replacement.
  SharedPublication(OpenedWorld world, FileDurability durability) {
    this.world = world;
    this.durability = durability;
    publication = new PlanPublication(world, durability);
    store = world.store();
    plans = store.resolve("plans");
    shares = world.root().resolve(ProtectionShareFile.PATH);
    server = store.resolve("protections.json");
    marker = world.root().resolve(PENDING);
    nextMarker = store.resolve(".protection-shares-decision");
    nextShares = store.resolve(".protection-shares-next");
    nextServer = store.resolve(".protections-next");
    nextProof = plans.resolve(".publish-coverage");
  }

  /// An already activated world always has both files. A missing lock is permitted only before the
  /// first publisher creates it. Recheck that absence before returning an unlocked read.
  ProtectionShares readCommitted() throws IOException {
    if (StoreLocks.publicationLockAbsent(world)) {
      var record = read();
      if (StoreLocks.publicationLockAbsent(world)) return record;
    }
    try (var _ = StoreLocks.readPublication(world)) {
      return read();
    }
  }

  /// Validate the complete record and the exact server bytes before using either.
  ProtectionShares read() throws IOException {
    if (present(marker) || present(world.root().resolve(PlanPaths.pending(world)))) {
      throw new Refusal("AE4407 Unsettled protection publication in " + store.getFileName() + ".");
    }
    var record = checked(shares, bytes(shares));
    if (!Arrays.equals(bytes(server), ProtectionShareFile.serverBytes(record))) {
      throw new Refusal(
          "AE4407 .ae-world/protections.json differs from " + ProtectionShareFile.PATH);
    }
    return record;
  }

  /// Preserve the codec's diagnosis of a damaged assembly.
  private ProtectionShares checked(Path path, byte[] bytes) throws Refusal {
    return switch (ProtectionShareFile.read(world.world(), bytes)) {
      case Reading.Accepted<ProtectionShares> accepted -> accepted.value();
      case Reading.Refused<ProtectionShares> refused ->
          throw new Refusal(SiteDirectory.relative(world.root(), path), refused.refusal().reason());
    };
  }

  /// Stage all new bytes before making the decision durable. Only uncommitted scratch can be
  /// discarded. The caller validated the old pair and the retained directory under this lock.
  void publish(
      PlanFiles.Built plan,
      Map<String, byte[]> files,
      byte[] proof,
      ProtectionShares before,
      ProtectionShares after,
      Operation operation)
      throws IOException {
    var coverage = coverage(plan.planId());
    var previousProof = previousProof(coverage);
    if (operation == Operation.INSTALL && previousProof.isPresent()) throw damaged(coverage);
    prepare();
    if (operation == Operation.INSTALL) publication.stagePlan(plan);
    var record = stageProtections(after);
    stage(nextProof, proof);
    commit(
        new SharedCommit(
            plan.planId(),
            operation == Operation.INSTALL,
            Fingerprint.of(ProtectionShareFile.write(before)),
            Fingerprint.of(ProtectionShareFile.serverBytes(before)),
            record,
            previousProof,
            Fingerprint.of(proof),
            SharedCommit.fingerprint(files)));
  }

  /// Only uncommitted scratch can be discarded.
  private void prepare() throws IOException {
    Files.createDirectories(plans);
    WorldView.checkManagedParent(world.root(), publication.stagedPlan());
    publication.clearStagedPlan();
    for (var path : List.of(nextMarker, nextProof, nextShares, nextServer)) {
      if (present(path)) {
        requireFile(path);
        Files.delete(path);
      }
    }
  }

  /// Derive the server list from the same record as the staged shares.
  private Fingerprint stageProtections(ProtectionShares after) throws IOException {
    var record = ProtectionShareFile.write(after);
    stage(nextShares, record);
    stage(nextServer, ProtectionShareFile.serverBytes(after));
    return Fingerprint.of(record);
  }

  /// Force the sources and their parents before making the decision visible.
  private void commit(SharedDecision decision) throws IOException {
    stage(nextMarker, decision.bytes());
    durability.force(plans);
    durability.force(store);
    durability.force(world.root());
    Files.move(nextMarker, marker, StandardCopyOption.ATOMIC_MOVE);
    recover();
  }

  private void stage(Path path, byte[] bytes) throws IOException {
    durability.write(path, bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
  }

  private Optional<Fingerprint> previousProof(Path path) throws IOException {
    return present(path) ? Optional.of(Fingerprint.of(bytes(path))) : Optional.empty();
  }

  /// A previous attempt may have consumed any prefix of the sources. Force the decision again
  /// before moving anything, and force each parent even when its rename already happened.
  void recover() throws IOException {
    if (!present(marker)) return;
    if (present(nextMarker)) throw damaged(nextMarker);
    var ordinary = world.root().resolve(PlanPaths.pending(world));
    if (present(ordinary)) throw damaged(ordinary);
    var decision = SharedDecision.read(bytes(marker));
    if (decision instanceof SharedCommit plan) {
      checkPlan(plan, plans.resolve(plan.id()));
      checkProof(plan, coverage(plan.id()));
    } else {
      if (present(nextProof)) throw damaged(nextProof);
      if (present(publication.stagedPlan())) throw damaged(publication.stagedPlan());
    }
    checkProtections(decision);
    durability.force(store);
    install(nextShares, shares);
    // A durable server rename must never outlive the share it describes, even on retry.
    durability.force(store);
    install(nextServer, server);
    durability.force(store);
    if (decision instanceof SharedCommit plan) {
      install(nextProof, coverage(plan.id()));
      durability.force(plans);
      if (present(publication.stagedPlan())) {
        Files.move(
            publication.stagedPlan(), plans.resolve(plan.id()), StandardCopyOption.ATOMIC_MOVE);
      }
      durability.force(plans);
    }
    Files.delete(marker);
    durability.force(store);
  }

  /// A renewal requires the original directory. An installation has exactly one source or target.
  private void checkPlan(SharedCommit decision, Path target) throws IOException {
    boolean staged = present(publication.stagedPlan());
    if (staged && !decision.installing()) {
      throw new Refusal(
          SiteDirectory.relative(world.root(), publication.stagedPlan()),
          "A renewal retains the published plan and cannot have a staged directory.");
    }
    if (staged && present(target)) throw damaged(target);
    if (decision.installing() && !staged && present(nextProof)) throw damaged(target);
    var location = staged ? PlanReader.Location.STAGED : PlanReader.Location.PUBLISHED;
    var directory = staged ? publication.stagedPlan() : target;
    try {
      var files = SharedCells.files(world, decision.id(), location);
      if (!SharedCommit.fingerprint(files).equals(decision.plan())) throw damaged(directory);
    } catch (Refusal invalid) {
      if (invalid.path().isPresent()) throw invalid;
      throw new Refusal(SiteDirectory.relative(world.root(), directory), invalid.reason());
    }
  }

  /// A consumed proof requires both protection renames. A staged proof may replace only the exact
  /// previous bytes. Older decisions cannot authorize replacing a surviving proof.
  private void checkProof(SharedCommit decision, Path coverage) throws IOException {
    if (decision.installing() && decision.previousProof().isPresent()) throw damaged(coverage);
    if (present(nextProof)) {
      if (!Fingerprint.of(bytes(nextProof)).equals(decision.proof())) throw damaged(nextProof);
      if (!previousProof(coverage).equals(decision.previousProof())) {
        throw new Refusal(
            SiteDirectory.relative(world.root(), coverage), "Cannot prove the previous coverage.");
      }
    } else if (present(nextServer)
        || present(nextShares)
        || !Fingerprint.of(bytes(coverage)).equals(decision.proof())) {
      throw damaged(coverage);
    }
  }

  /// Both live files must still exist. A consumed share source requires the exact new record. Until
  /// the server rename, the old list is valid only beside the old or just installed share.
  private void checkProtections(SharedDecision decision) throws IOException {
    var current = bytes(shares);
    var previous = checked(shares, current);
    var live = Fingerprint.of(current);
    boolean staged = present(nextShares);
    if (!live.equals(staged ? decision.before() : decision.after())) throw damaged(shares);
    var next = staged ? bytes(nextShares) : current;
    if (!Fingerprint.of(next).equals(decision.after())) throw damaged(nextShares);
    var after = checked(staged ? nextShares : shares, next);
    if (decision instanceof SharedDecision.Removal removal) {
      if (after.shares().containsKey(removal.assembly())) throw damaged(marker);
      if (staged) checkRemoval(removal.assembly(), previous, after);
    }
    var expected = ProtectionShareFile.serverBytes(after);
    var list = bytes(server);
    if (present(nextServer)) {
      checkServerSource(decision, expected, list);
      if (staged && !Arrays.equals(list, ProtectionShareFile.serverBytes(previous))) {
        throw damaged(server);
      }
    } else if (staged || !Arrays.equals(list, expected)) {
      throw damaged(server);
    }
  }

  /// A staged list may replace only the server bytes bound by the decision.
  private void checkServerSource(SharedDecision decision, byte[] expected, byte[] list)
      throws IOException {
    if (!Arrays.equals(bytes(nextServer), expected)) throw damaged(nextServer);
    if (!Fingerprint.of(list).equals(decision.serverBefore())) throw damaged(server);
  }

  /// While both records survive, prove that only the named share was removed. Once the source is
  /// consumed, the decision binds the installed bytes.
  private void checkRemoval(String name, ProtectionShares before, ProtectionShares after)
      throws Refusal {
    if (!before.shares().containsKey(name) || !before.without(name).equals(after)) {
      throw damaged(marker);
    }
  }

  private Path coverage(String id) {
    return world.root().resolve(PlanPaths.coverage(world, id));
  }

  private static void install(Path source, Path target) throws IOException {
    if (present(source)) Files.move(source, target, StandardCopyOption.ATOMIC_MOVE);
  }

  private static boolean present(Path path) {
    return !Files.notExists(path, LinkOption.NOFOLLOW_LINKS);
  }

  /// Reject links, absent files and unreadable files before checking fingerprints.
  private byte[] bytes(Path path) throws IOException {
    requireFile(path);
    try (var input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
      return input.readAllBytes();
    } catch (IOException failure) {
      throw damaged(path);
    }
  }

  private void requireFile(Path path) throws IOException {
    WorldView.checkManagedParent(world.root(), path);
    if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) throw damaged(path);
  }

  private Refusal damaged(Path path) {
    return new Refusal(
        SiteDirectory.relative(world.root(), path), "Missing, unreadable or altered.");
  }
}
