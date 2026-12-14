package org.assemblyengine.build;

import java.io.IOException;
import org.assemblyengine.build.fixtures.FixtureJars;
import org.gradle.api.DefaultTask;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;

/// Checks the independent archive inventory before any fixture materialization or consumer runs.
public abstract class FixtureJarInventoryCheck extends DefaultTask {
  /// The checkout whose source archives and declared inventory must agree.
  @Internal
  public abstract DirectoryProperty getRepository();

  /// The catalog, recipe manifest and every tree containing classified source archives.
  @InputFiles
  @PathSensitive(PathSensitivity.RELATIVE)
  public abstract ConfigurableFileCollection getInventoryFiles();

  /// Rejects an incomplete partition, changed retained bytes or a restored generated source
  /// archive.
  @TaskAction
  public void check() throws IOException {
    FixtureJars.validateInventory(getRepository().get().getAsFile().toPath());
  }
}
