package org.assemblyengine.build;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.gradle.api.Action;
import org.gradle.api.Task;

/// What lets a gate that only reads files be up to date.
///
/// A task that declares no output runs on every build, because Gradle has nothing to compare. A
/// gate declares a stamp that its last action writes, so Gradle compares the task's declared inputs
/// with those of the last run and skips it only when every one is byte for byte the same. The stamp
/// is written only after the check returned, so a gate that failed has no stamp for its inputs and
/// reruns, and a gate whose inputs changed back to a passing state is skipped only because it
/// passed on exactly those bytes. The stamp's content is fixed, so it adds no nondeterminism.
///
/// Gradle keeps the history of the last run that succeeded, so a run that fails leaves the passing
/// state's inputs on record. The next plain run would equal that state and be skipped, though the
/// gate failed on the tree in between (a forced run, or a failure no declared input shows). The
/// stamp is therefore deleted before the check runs, so only a run that returned leaves it, and a
/// gate that failed has no stamp and reruns.
final class PassStamp {
  private PassStamp() {}

  /// Declares the stamp of a gate task, `build/gates/<task name>.passed` in the task's project.
  ///
  /// The actions are classes, not lambdas, because Gradle cannot track a lambda's implementation
  /// and a task with an untracked action is never up to date.
  static void declare(Task task) {
    File stamp =
        task.getProject()
            .getLayout()
            .getBuildDirectory()
            .file("gates/" + task.getName() + ".passed")
            .get()
            .getAsFile();
    task.getOutputs().file(stamp).withPropertyName("passed");
    task.doFirst("forgetPass", new DeleteStamp(stamp));
    task.doLast("recordPass", new WriteStamp(stamp));
  }

  private record DeleteStamp(File stamp) implements Action<Task> {
    @Override
    public void execute(Task task) {
      try {
        Files.deleteIfExists(stamp.toPath());
      } catch (IOException e) {
        throw new UncheckedIOException("cannot delete " + stamp, e);
      }
    }
  }

  private record WriteStamp(File stamp) implements Action<Task> {
    @Override
    public void execute(Task task) {
      try {
        Files.createDirectories(stamp.toPath().getParent());
        Files.writeString(stamp.toPath(), "passed\n", StandardCharsets.UTF_8);
      } catch (IOException e) {
        throw new UncheckedIOException("cannot write " + stamp, e);
      }
    }
  }
}
