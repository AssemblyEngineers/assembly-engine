package org.assemblyengine.engine.plan;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.Comparator;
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

/// Publishes a plan directory directly in the site's `.ae/plans/`. The plan is written to a
/// temporary directory beside its final place and moved into place, so no reader sees half a plan,
/// and republishing an existing id verifies the directory instead of rewriting it.
final class PlanPublisher {
  // `renders/` and `ir/` hold what the plan's fingerprints leave out, so a republish does not look
  // at them.
  private static final List<String> OUTSIDE_THE_PLAN = List.of("renders/", "ir/");

  private final Path site;

  PlanPublisher(Path site) {
    this.site = site;
  }

  /// Writes the plan, or confirms that the directory already holds the plan, and returns the plan's
  /// path relative to the site.
  String publish(PlanFiles.Built plan) throws EngineIoException {
    String path = PlanPaths.directory(plan.planId());
    Path plans = site.resolve(PlanPaths.PLANS);
    Path target = plans.resolve(plan.planId());

    try {
      Files.createDirectories(plans);

      if (Files.exists(target)) {
        verify(target, plan);

        return path;
      }

      Path temporary = SiteDirectory.createScratchDirectory(plans, "publish");

      try {
        write(temporary, plan);
        Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE);
      } catch (IOException e) {
        remove(temporary, e);
        throw e;
      }
    } catch (IOException e) {
      throw new EngineIoException(path, "publishing the plan", e);
    }
    return path;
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

  /// Removes the temporary directory after a failed publish, and keeps the failure that caused it.
  private static void remove(Path directory, IOException failure) {
    try {
      for (Path path :
          DirectoryTree.paths(directory).stream().sorted(Comparator.reverseOrder()).toList()) {
        Files.delete(path);
      }
    } catch (IOException cleanup) {
      failure.addSuppressed(cleanup);
    }
  }
}
