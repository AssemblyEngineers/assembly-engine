package org.assemblyengine.build.vanilla;

import java.io.IOException;
import org.assemblyengine.build.findings.Findings;
import org.gradle.api.DefaultTask;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;

/// Fails when the vanilla block pack's jar is not what the generator writes for its source, or its
/// source disagrees with the game's registry dump kept beside it.
public abstract class VanillaPackCheck extends DefaultTask {
  /// The repository root, which every path the check reads and reports is relative to.
  @Internal
  public abstract DirectoryProperty getRepository();

  /// The source, the registry dump and the jar, so the check reruns when any of them changes.
  @InputFiles
  @PathSensitive(PathSensitivity.RELATIVE)
  public abstract ConfigurableFileCollection getPackFiles();

  /// Runs the check.
  @TaskAction
  public void check() throws IOException {
    Findings.failIfAny(
        "vanillaPackCheck", VanillaPack.check(getRepository().get().getAsFile().toPath()));
  }
}
