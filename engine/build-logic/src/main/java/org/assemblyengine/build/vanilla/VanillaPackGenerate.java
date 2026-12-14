package org.assemblyengine.build.vanilla;

import java.io.IOException;
import org.assemblyengine.build.findings.Findings;
import org.gradle.api.DefaultTask;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.TaskAction;

/// Writes the vanilla block pack's jar from its source. It is the only way the jar changes, and it
/// runs only when asked, never as part of `check`.
public abstract class VanillaPackGenerate extends DefaultTask {
  /// The repository root, which every path the task reads and writes is relative to.
  @Internal
  public abstract DirectoryProperty getRepository();

  /// Writes the jar, or fails with the findings the source or the registry dump gives.
  @TaskAction
  public void generate() throws IOException {
    Findings.failIfAny(
        "vanillaPackGenerate", VanillaPack.generate(getRepository().get().getAsFile().toPath()));
  }
}
