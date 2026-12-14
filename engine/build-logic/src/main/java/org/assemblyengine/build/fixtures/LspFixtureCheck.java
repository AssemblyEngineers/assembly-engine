package org.assemblyengine.build.fixtures;

import java.io.IOException;
import org.assemblyengine.build.findings.Findings;
import org.gradle.api.DefaultTask;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.tasks.Classpath;
import org.gradle.api.tasks.InputDirectory;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;

/// Checks language-server examples using schemas, an independent transcript reader and the planner.
public abstract class LspFixtureCheck extends DefaultTask {
  /// The repository whose contracts and golden transcripts the gate reads.
  @Internal
  public abstract DirectoryProperty getRepository();

  /// The complete materialized fixture tree used by both transcript and planner inputs.
  @InputDirectory
  @PathSensitive(PathSensitivity.RELATIVE)
  public abstract DirectoryProperty getFixtureRoot();

  /// Every contract, fixture, raw byte payload and component jar the gate may read.
  @InputFiles
  @PathSensitive(PathSensitivity.ABSOLUTE)
  public abstract ConfigurableFileCollection getContractFiles();

  /// The built CLI and its runtime libraries used for the same-byte planning oracle.
  @Classpath
  public abstract ConfigurableFileCollection getPlannerClasspath();

  /// Checks all transcripts without starting a language server.
  @TaskAction
  public void check() throws IOException {
    var planner = new LspPlanning(getPlannerClasspath().getAsPath());
    var repository = getRepository().get().getAsFile().toPath();
    var fixtures = getFixtureRoot().get().getAsFile().toPath();
    Findings.failIfAny(
        "lspFixtures",
        FixtureRoots.withRoot(
            repository, fixtures, () -> LspFixtures.check(repository, planner::plan)));
  }
}
