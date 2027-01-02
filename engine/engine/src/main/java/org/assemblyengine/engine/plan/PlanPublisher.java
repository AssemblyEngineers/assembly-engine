package org.assemblyengine.engine.plan;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.command.Planned;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.language.SiteDirectory;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.plan.cells.ClaimDesign;
import org.assemblyengine.engine.plan.cells.CoverageProof;
import org.assemblyengine.engine.plan.cells.SharedCells;
import org.assemblyengine.engine.plan.directory.DirectoryTree;
import org.assemblyengine.engine.plan.directory.PlanPaths;
import org.assemblyengine.engine.plan.directory.PlanReader;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.engine.schema.Tree;
import org.assemblyengine.engine.store.FileDurability;
import org.assemblyengine.engine.store.StoreLocks;
import org.jspecify.annotations.Nullable;

/// Publishes a site's protections and immutable plan under the same lock. The protections reach
/// their place before a new plan can be found. An existing plan is verified before any change to
/// protections and is kept byte for byte.
final class PlanPublisher {
  // `renders/` and `ir/` hold what the plan's fingerprints leave out, so a republish does not look
  // at them.
  private static final List<String> OUTSIDE_THE_PLAN = List.of("renders/", "ir/");

  private final Path site;
  private final @Nullable WorldView layout;
  private final FileDurability durability;

  PlanPublisher(Path site) {
    this(site, FileDurability.SYSTEM);
  }

  PlanPublisher(Path site, FileDurability durability) {
    this.site = site;
    this.layout = null;
    this.durability = durability;
  }

  /// Publishes only within the world store, under the caller's world operation lock.
  PlanPublisher(WorldView layout) {
    this(layout, FileDurability.SYSTEM);
  }

  /// Uses the caller's durability boundary for interruption tests.
  PlanPublisher(WorldView layout, FileDurability durability) {
    this.site = layout.root();
    this.layout = layout;
    this.durability = durability;
  }

  /// Publish only the checked comparison, replacing just this assembly's share.
  Planned publishShared(Planner.SharedPlan comparison, Runnable beforeWrite) throws IOException {
    var world = comparison.claims().acting();
    if (layout != world) throw new IllegalArgumentException("Expected the locked assembly.");
    var plan = comparison.files();
    var id = plan.planId();
    var checked = SharedCells.checked(world, id, plan.files());
    if (!checked.rows().equals(comparison.claims().rows())
        || !checked.rows().stream()
            .map(row -> row.at())
            .distinct()
            .sorted()
            .toList()
            .equals(comparison.coverage().footprint())) {
      throw new ClaimDesign.Refusal("AE4407 The plan's cells differ from the checked cells.");
    }
    try (var _ = StoreLocks.sharedPublication(world)) {
      var publication = new SharedPublication(world, durability);
      var shares = publication.read();
      var directory = site.resolve(PlanPaths.directory(world, id));
      WorldView.checkManagedParent(site, directory);
      if (PlanPaths.imported(world, id)) {
        throw new ClaimDesign.Refusal("AE4407 " + id + " collides with imported history.");
      }
      boolean installing = Files.notExists(directory, LinkOption.NOFOLLOW_LINKS);
      var files = installing ? plan.files() : verifyShared(world, plan);
      byte[] proof = CoverageProof.build(PlanFiles.manifest(files), comparison.coverage());
      var next = shares.replace(world.assembly(), comparison.local().site());
      var operation =
          installing ? SharedPublication.Operation.INSTALL : SharedPublication.Operation.RENEW;
      beforeWrite.run();
      publication.publish(plan, files, proof, shares, next, operation);
      // Shared reuse verifies the stored snapshot against the locked selection.
      return new Planned(
          id,
          PlanPaths.directory(world, id),
          plan.findings(),
          Optional.of(new Planned.Publication(plan.snapshot(), plan.snapshot())),
          comparison.local().unchanged());
    }
  }

  /// Reuse can retain a different engine build, but the snapshot must be the one just compared.
  private static Map<String, byte[]> verifyShared(OpenedWorld world, PlanFiles.Built plan)
      throws IOException {
    var stored = SharedCells.files(world, plan.planId(), PlanReader.Location.PUBLISHED);
    var checked = SharedCells.checked(world, plan.planId(), stored);
    var manifest = PlanFiles.manifest(stored);
    if (!PlanFiles.withoutInfo(manifest)
            .equals(PlanFiles.withoutInfo(PlanFiles.manifest(plan.files())))
        || !plan.snapshot().text().equals(checked.plan().origin().snapshot())) {
      throw new ClaimDesign.Refusal(
          "AE4407 "
              + PlanPaths.directory(world, plan.planId())
              + "/manifest.json differs from the locked comparison.");
    }
    verifyContents(plan, stored);
    return stored;
  }

  /// Even a matching short ID and file fingerprints must name the exact new bytes.
  private static void verifyContents(PlanFiles.Built plan, Map<String, byte[]> stored)
      throws ClaimDesign.Refusal {
    if (!stored.keySet().equals(plan.files().keySet())) {
      throw new ClaimDesign.Refusal(
          "AE4407 " + plan.planId() + " holds the files " + stored.keySet());
    }
    for (var file : plan.files().entrySet()) {
      if (!file.getKey().equals(PlanFiles.MANIFEST)
          && !Arrays.equals(file.getValue(), stored.get(file.getKey()))) {
        throw new ClaimDesign.Refusal(
            "AE4407 "
                + plan.planId()
                + "/"
                + file.getKey()
                + " differs from the locked comparison.");
      }
    }
  }

  /// Installs the protections with the plan and returns the snapshot of the manifest that won
  /// publication, as observed under the publication lock.
  Planned publish(PlanFiles.Built plan, byte[] protections) throws EngineIoException {
    String path =
        layout == null
            ? PlanPaths.directory(plan.planId())
            : PlanPaths.directory(layout, plan.planId());
    Path plans = site.resolve(layout == null ? PlanPaths.PLANS : PlanPaths.plans(layout));
    if (layout != null && PlanPaths.imported(layout, plan.planId())) {
      throw new EngineIoException(
          path, "publishing the plan", new IOException("Plan ID collides with imported history"));
    }

    try (StoreLocks.Publication lock =
        layout == null ? StoreLocks.publish(site) : StoreLocks.publish(layout)) {
      WorldView.checkManagedParent(site, plans.resolve(".publish"));
      Files.createDirectories(plans);
      var publication =
          layout == null
              ? new PlanPublication(site, durability)
              : new PlanPublication(layout, durability);
      publication.recover();

      Fingerprint effectiveSnapshot = install(publication, plan, protections, plans);
      var published =
          new Planned(
              plan.planId(),
              path,
              plan.findings(),
              Optional.of(new Planned.Publication(plan.snapshot(), effectiveSnapshot)));
      try {
        publication.clear();
      } catch (IOException _) {
        // The commit stands. The next publisher can clear the remaining staging paths.
        return lock.keeping(published);
      }
      return lock.keeping(published);
    } catch (EngineIoException e) {
      throw e;
    } catch (IOException e) {
      throw new EngineIoException(path, "publishing the plan", e);
    }
  }

  /// Stages both artifacts before changing the protections a reader can see.
  private Fingerprint install(
      PlanPublication publication, PlanFiles.Built plan, byte[] protections, Path plans)
      throws IOException {
    Path target = plans.resolve(plan.planId());
    boolean installing = !Files.exists(target);
    Fingerprint effectiveSnapshot = installing ? plan.snapshot() : verify(target, plan);
    try {
      if (installing) {
        publication.stagePlan(plan);
      }
      publication.stageProtections(protections);
      if (installing) {
        publication.markPending();
      }
      publication.replaceProtections();
      if (installing) {
        Files.move(publication.stagedPlan(), target, StandardCopyOption.ATOMIC_MOVE);
      }
    } catch (IOException e) {
      try {
        publication.recover();
      } catch (IOException rollback) {
        e.addSuppressed(rollback);
      }
      throw e;
    }
    if (installing) {
      // The rename may already have persisted. If forcing fails, leave the marker for recovery.
      durability.force(plans);
    }
    return effectiveSnapshot;
  }

  /// Checks that the existing directory holds exactly the plan's files, and that each has the bytes
  /// the id vouches for. A directory named by a plan id that holds other bytes breaks the rule that
  /// the id names the content.
  private static Fingerprint verify(Path directory, PlanFiles.Built plan) throws IOException {
    List<String> existing = filesOf(directory);
    List<String> expected = plan.files().keySet().stream().sorted(CodePointOrder.INSTANCE).toList();

    if (!existing.equals(expected)) {
      throw new EngineFault(
          "published-plan-is-its-id", plan.planId() + " holds the files " + existing);
    }

    Fingerprint snapshot = verifyManifest(directory, plan);
    for (Map.Entry<String, byte[]> file : plan.files().entrySet()) {
      if (file.getKey().equals(PlanFiles.MANIFEST)) {
        continue;
      }
      byte[] stored = Files.readAllBytes(directory.resolve(file.getKey()));
      if (!Arrays.equals(stored, file.getValue())) {
        throw differentBytes(plan, file.getKey());
      }
    }
    return snapshot;
  }

  /// The plan id leaves out the publishing run's snapshot digest and engine build. The stored
  /// values may differ, but the metadata must still have the shape required by plan readers.
  private static Fingerprint verifyManifest(Path directory, PlanFiles.Built plan)
      throws IOException {
    byte[] stored = Files.readAllBytes(directory.resolve(PlanFiles.MANIFEST));
    byte[] built = PlanFiles.manifest(plan.files());
    JsonObject expected =
        PlanFiles.withoutInfo(built).orElseThrow(() -> differentBytes(plan, PlanFiles.MANIFEST));
    if (!(CanonicalJson.read(stored) instanceof ReadResult.Accepted(JsonObject manifest))
        || !expected.equals(PlanFiles.withoutInfo(manifest))) {
      throw differentBytes(plan, PlanFiles.MANIFEST);
    }

    var root = Tree.of(manifest, PlanReading.Stage.SCHEMA.cause(), PlanFiles.MANIFEST);
    try {
      return new Fingerprint(PlanReader.snapshotOf(root));
    } catch (Abort invalid) {
      throw new EngineFault(
          "published-plan-is-its-id",
          plan.planId() + " has invalid manifest metadata. " + invalid.refusal().reason(),
          invalid);
    }
  }

  private static EngineFault differentBytes(PlanFiles.Built plan, String path) {
    return new EngineFault(
        "published-plan-is-its-id", plan.planId() + " holds other bytes in " + path);
  }

  /// The paths of the plan's files, in code point order and with `/` between names.
  private static List<String> filesOf(Path directory) throws IOException {
    return DirectoryTree.paths(directory).stream()
        .filter(Files::isRegularFile)
        .map(file -> SiteDirectory.relative(directory, file))
        .filter(path -> OUTSIDE_THE_PLAN.stream().noneMatch(path::startsWith))
        .sorted(CodePointOrder.INSTANCE)
        .toList();
  }
}
