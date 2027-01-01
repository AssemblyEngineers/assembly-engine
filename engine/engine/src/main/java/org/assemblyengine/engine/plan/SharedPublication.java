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
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.plan.cells.ClaimDesign.Refusal;
import org.assemblyengine.engine.plan.cells.SharedCells;
import org.assemblyengine.engine.plan.directory.PlanPaths;
import org.assemblyengine.engine.plan.directory.PlanReader;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.store.FileDurability;
import org.assemblyengine.engine.store.StoreLocks;

/// The caller holds the world lock before taking the publication lock. The forced marker commits
/// the whole comparison. Readers refuse while it exists. Recovery checks the decision and all files
/// before consuming any remaining sources, with a new plan directory installed last.
final class SharedPublication {
  /// Whether the directory already exists and must be retained.
  enum Operation {
    INSTALL,
    RENEW
  }

  /// A reader observes a committed publication. Only a publisher can finish recovery.
  enum Access {
    READ,
    PUBLISH
  }

  static final String PENDING = ".ae-world/.protection-shares-pending";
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
    var record = checked(bytes(shares));
    if (!Arrays.equals(bytes(server), ProtectionShareFile.serverBytes(record))) {
      throw new Refusal(
          "AE4407 .ae-world/protections.json differs from " + ProtectionShareFile.PATH);
    }
    return record;
  }

  /// Preserve the codec's diagnosis of a damaged assembly.
  private ProtectionShares checked(byte[] bytes) throws Refusal {
    return switch (ProtectionShareFile.read(world.world(), bytes)) {
      case Reading.Accepted<ProtectionShares> accepted -> accepted.value();
      case Reading.Refused<ProtectionShares> refused ->
          throw new Refusal(
              "AE4407 " + ProtectionShareFile.PATH + " " + refused.refusal().reason());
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
    if (present(coverage)) requireFile(coverage);
    Files.createDirectories(plans);
    WorldView.checkManagedParent(world.root(), publication.stagedPlan());
    publication.clearStagedPlan();
    for (var path : List.of(nextMarker, nextProof, nextShares, nextServer)) {
      if (present(path)) {
        requireFile(path);
        Files.delete(path);
      }
    }
    if (operation == Operation.INSTALL) publication.stagePlan(plan);
    var record = ProtectionShareFile.write(after);
    stage(nextShares, record);
    stage(nextServer, ProtectionShareFile.serverBytes(after));
    stage(nextProof, proof);
    var decision =
        new SharedCommit(
            plan.planId(),
            operation == Operation.INSTALL,
            Fingerprint.of(ProtectionShareFile.write(before)),
            Fingerprint.of(ProtectionShareFile.serverBytes(before)),
            Fingerprint.of(record),
            Fingerprint.of(proof),
            SharedCommit.fingerprint(files));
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

  /// A previous attempt may have consumed any prefix of the sources. Force the decision again
  /// before moving anything, and force each parent even when its rename already happened.
  void recover() throws IOException {
    if (!present(marker)) return;
    if (present(world.root().resolve(PlanPaths.pending(world)))) {
      throw new Refusal("AE4407 Competing plan publications.");
    }
    var decision = SharedCommit.read(bytes(marker));
    var target = plans.resolve(decision.id());
    var coverage = coverage(decision.id());
    checkPlan(decision, target);
    var proof = present(nextProof) ? nextProof : coverage;
    if (!Fingerprint.of(bytes(proof)).equals(decision.proof())) throw damaged(proof);
    if (present(coverage)) requireFile(coverage);
    checkProtections(decision);
    durability.force(store);
    install(nextShares, shares);
    // A durable server rename must never outlive the share it describes, even on retry.
    durability.force(store);
    install(nextServer, server);
    durability.force(store);
    install(nextProof, coverage);
    durability.force(plans);
    if (present(publication.stagedPlan())) {
      Files.move(publication.stagedPlan(), target, StandardCopyOption.ATOMIC_MOVE);
    }
    durability.force(plans);
    Files.delete(marker);
    durability.force(store);
  }

  /// A renewal requires the original directory. An installation has exactly one source or target.
  private void checkPlan(SharedCommit decision, Path target) throws IOException {
    boolean staged = present(publication.stagedPlan());
    if (staged && (!decision.installing() || present(target))) throw damaged(target);
    var location = staged ? PlanReader.Location.STAGED : PlanReader.Location.PUBLISHED;
    var files = SharedCells.files(world, decision.id(), location);
    if (!SharedCommit.fingerprint(files).equals(decision.plan())) throw damaged(target);
  }

  /// Both live files must still exist. A consumed share source requires the exact new record. Until
  /// the server rename, the old list is valid only beside the old or just installed share.
  private void checkProtections(SharedCommit decision) throws IOException {
    var current = bytes(shares);
    checked(current);
    var live = Fingerprint.of(current);
    boolean staged = present(nextShares);
    if (!live.equals(staged ? decision.before() : decision.after())) throw damaged(shares);
    var next = staged ? bytes(nextShares) : current;
    if (!Fingerprint.of(next).equals(decision.after())) throw damaged(nextShares);
    var expected = ProtectionShareFile.serverBytes(checked(next));
    var list = bytes(server);
    if (present(nextServer)) {
      if (!Arrays.equals(bytes(nextServer), expected)) throw damaged(nextServer);
      if (!Fingerprint.of(list).equals(decision.serverBefore())) {
        throw damaged(server);
      }
    } else if (staged || !Arrays.equals(list, expected)) {
      throw damaged(server);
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
        "AE4407 Missing, unreadable or altered " + world.root().relativize(path) + ".");
  }
}
