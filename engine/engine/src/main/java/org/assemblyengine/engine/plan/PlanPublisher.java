package org.assemblyengine.engine.plan;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.language.SiteDirectory;
import org.assemblyengine.engine.plan.directory.DirectoryTree;
import org.assemblyengine.engine.plan.directory.PlanPaths;
import org.assemblyengine.engine.store.StoreLocks;

/// Publishes a site's protections and immutable plan under the same lock. The protections reach
/// their place before a new plan can be found. An existing plan is verified before any change to
/// protections and is kept byte for byte.
final class PlanPublisher {
  // `renders/` and `ir/` hold what the plan's fingerprints leave out, so a republish does not look
  // at them.
  private static final List<String> OUTSIDE_THE_PLAN = List.of("renders/", "ir/");

  private final Path site;

  PlanPublisher(Path site) {
    this.site = site;
  }

  /// Installs the protections with the plan and gives the plan's path relative to the site.
  String publish(PlanFiles.Built plan, byte[] protections) throws EngineIoException {
    String path = PlanPaths.directory(plan.planId());
    Path plans = site.resolve(PlanPaths.PLANS);
    Path target = plans.resolve(plan.planId());

    try (StoreLocks.Publication lock = StoreLocks.publish(site)) {
      Files.createDirectories(plans);
      var publication = new PlanPublication(site);
      publication.recover();

      install(publication, plan, protections, target);
      try {
        publication.clear();
      } catch (IOException _) {
        // The commit stands. The next publisher can clear the remaining staging paths.
        return lock.keeping(path);
      }
      return lock.keeping(path);
    } catch (EngineIoException e) {
      throw e;
    } catch (IOException e) {
      throw new EngineIoException(path, "publishing the plan", e);
    }
  }

  /// Stages both artifacts before changing the protections a reader can see.
  private static void install(
      PlanPublication publication, PlanFiles.Built plan, byte[] protections, Path target)
      throws IOException {
    boolean installing = !Files.exists(target);
    if (!installing) {
      verify(target, plan);
    }
    try {
      if (installing) {
        Files.createDirectory(publication.stagedPlan());
        write(publication.stagedPlan(), plan);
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
  }

  /// Writes every file of the plan under the directory, making the directories it needs.
  private static void write(Path directory, PlanFiles.Built plan) throws IOException {
    for (Map.Entry<String, byte[]> file : plan.files().entrySet()) {
      Path target = directory.resolve(file.getKey());
      Files.createDirectories(target.getParent());
      Files.write(target, file.getValue());
    }
  }

  /// Checks that the existing directory holds exactly the plan's files, and that each has the bytes
  /// the id vouches for. A directory named by a plan id that holds other bytes breaks the rule that
  /// the id names the content.
  private static void verify(Path directory, PlanFiles.Built plan) throws IOException {
    List<String> existing = filesOf(directory);
    List<String> expected = plan.files().keySet().stream().sorted(CodePointOrder.INSTANCE).toList();

    if (!existing.equals(expected)) {
      throw new EngineFault(
          "published-plan-is-its-id", plan.planId() + " holds the files " + existing);
    }

    for (Map.Entry<String, byte[]> file : plan.files().entrySet()) {
      byte[] stored = Files.readAllBytes(directory.resolve(file.getKey()));
      if (!holds(file.getKey(), stored, file.getValue())) {
        throw new EngineFault(
            "published-plan-is-its-id", plan.planId() + " holds other bytes in " + file.getKey());
      }
    }
  }

  /// Whether a stored file has the bytes the plan would write. The manifest's `info` records the
  /// snapshot's tick and the engine build of the run that wrote it, which the plan id leaves out,
  /// so the stored `info` stays and only the rest of the manifest has to match.
  private static boolean holds(String name, byte[] stored, byte[] expected) {
    if (!name.equals(PlanFiles.MANIFEST)) {
      return Arrays.equals(stored, expected);
    }

    Optional<JsonValue> wanted = PlanFiles.withoutInfo(expected);
    return wanted.isPresent() && wanted.equals(PlanFiles.withoutInfo(stored));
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
