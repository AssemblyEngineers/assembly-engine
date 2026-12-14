package org.assemblyengine.build.findings;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import org.assemblyengine.build.reference.FindingCatalog;
import org.gradle.api.DefaultTask;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;

/// Fails when the finding catalog disagrees with its schema, the fixtures or the main source.
public abstract class FindingCatalogCheck extends DefaultTask {
  /// The repository root, which every path the check reads and reports is relative to.
  @Internal
  public abstract DirectoryProperty getRepository();

  /// The catalog, its schema, and the fixture inputs.
  @InputFiles
  @PathSensitive(PathSensitivity.ABSOLUTE)
  public abstract ConfigurableFileCollection getContractFiles();

  /// Every engine module's main Java source.
  @InputFiles
  @PathSensitive(PathSensitivity.ABSOLUTE)
  public abstract ConfigurableFileCollection getSources();

  /// Runs the check.
  @TaskAction
  public void check() throws IOException {
    Path repository = getRepository().get().getAsFile().toPath();
    List<String> sources =
        getSources().getFiles().stream()
            .map(f -> repository.relativize(f.toPath()).toString().replace('\\', '/'))
            .sorted()
            .toList();
    List<String> live = List.of("engine/conformance/fixtures");

    Findings.failIfAny("findingCatalogCheck", FindingCatalog.check(repository, sources, live));
  }
}
