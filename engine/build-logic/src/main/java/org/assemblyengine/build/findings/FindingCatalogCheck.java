package org.assemblyengine.build.findings;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.assemblyengine.build.reference.FindingCatalog;
import org.gradle.api.DefaultTask;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;

/// Checks the finding catalog and the examples in product text.
public abstract class FindingCatalogCheck extends DefaultTask {
  private static final Pattern REAL_EXTENSION =
      Pattern.compile("earthworks|urban[\\s_.-]*infrastructure|roadways", Pattern.CASE_INSENSITIVE);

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

  /// Text shipped with the modules, including labels and help.
  @InputFiles
  @PathSensitive(PathSensitivity.ABSOLUTE)
  public abstract ConfigurableFileCollection getTextResources();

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

    var findings = new ArrayList<>(FindingCatalog.check(repository, sources, live));
    // The catalog supplies CLI and editor prose. Main sources include the published API docs.
    // Test inputs may supply their own component names.
    var texts = new ArrayList<>(sources);
    texts.add(FindingCatalog.CATALOG);
    for (var resource : getTextResources()) {
      texts.add(repository.relativize(resource.toPath()).toString().replace('\\', '/'));
    }
    for (String path : texts.stream().sorted().toList()) {
      checkExamples(repository, path, findings);
    }
    Findings.failIfAny("findingCatalogCheck", findings);
  }

  private static void checkExamples(Path repository, String path, List<Finding> findings)
      throws IOException {
    Path file = repository.resolve(path);
    if (!Files.isRegularFile(file)) {
      return;
    }
    List<String> lines = Files.readAllLines(file);
    for (int i = 0; i < lines.size(); i++) {
      var match = REAL_EXTENSION.matcher(lines.get(i));
      if (match.find()) {
        findings.add(
            new Finding(path, i + 1, "use a made-up component instead of " + match.group()));
      }
    }
  }
}
