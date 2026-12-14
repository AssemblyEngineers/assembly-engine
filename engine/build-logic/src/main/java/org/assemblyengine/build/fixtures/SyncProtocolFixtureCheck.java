package org.assemblyengine.build.fixtures;

import java.io.IOException;
import org.assemblyengine.build.findings.Findings;
import org.gradle.api.DefaultTask;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;

/// Fails when a sync protocol fixture disagrees with its contract, or when there are none.
public abstract class SyncProtocolFixtureCheck extends DefaultTask {
  // Both are plain input files rather than a required file and directory, so that a missing one is
  // reported as a finding instead of as a task validation error.

  /// The sync protocol's OpenAPI contract.
  @InputFiles
  @PathSensitive(PathSensitivity.RELATIVE)
  public abstract RegularFileProperty getContract();

  /// The fixture directory, `engine/conformance/fixtures/sync-protocol`.
  @InputFiles
  @PathSensitive(PathSensitivity.RELATIVE)
  public abstract DirectoryProperty getFixtures();

  /// Runs the check.
  @TaskAction
  public void check() throws IOException {
    Findings.failIfAny(
        "syncProtocolFixtures",
        SyncProtocolFixtures.check(
            getContract().get().getAsFile().toPath(), getFixtures().get().getAsFile().toPath()));
  }
}
