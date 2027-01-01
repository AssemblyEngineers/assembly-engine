package org.assemblyengine.build.api;

import java.io.IOException;
import java.lang.module.ModuleDescriptor.Version;
import java.util.ArrayList;
import java.util.List;
import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputDirectory;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;

/// Fails when a module's API differs from the one published under the same version.
public abstract class PublishedApiCheck extends DefaultTask {
  /// The module's compiled classes.
  @InputDirectory
  @PathSensitive(PathSensitivity.RELATIVE)
  public abstract DirectoryProperty getClasses();

  /// The record of the last published version. A collection, so that a missing file reaches this
  /// check, which says how to write it.
  @InputFiles
  @PathSensitive(PathSensitivity.NONE)
  public abstract ConfigurableFileCollection getRecord();

  /// The module's name in the build.
  @Input
  public abstract Property<String> getModule();

  /// The version the module has now.
  @Input
  public abstract Property<String> getModuleVersion();

  /// True before a publication, when a version that is not recorded yet fails too.
  @Input
  public abstract Property<Boolean> getPublishing();

  /// Runs the check.
  @TaskAction
  public void check() throws IOException {
    String module = getModule().get();
    var file = getRecord().getSingleFile().toPath();
    String recording =
        "Run `./gradlew :" + module + ":recordPublishedApi` and commit " + file.getFileName() + ".";
    if (!file.toFile().exists()) {
      throw failure(module + " has no record of its published API. " + recording);
    }

    ApiRecord record = ApiRecord.read(file);
    Version version = Version.parse(getModuleVersion().get());
    int order = version.compareTo(record.version());
    if (order < 0) {
      throw failure(
          module + " has version " + version + ", but " + record.version() + " is published.");
    }
    if (order > 0) {
      if (getPublishing().get()) {
        throw failure(module + " " + version + " is not recorded. " + recording);
      }
      return;
    }

    List<String> surface = ApiSurface.read(getClasses().get().getAsFile().toPath());
    List<String> differences = differences(record.surface(), surface);
    if (!differences.isEmpty()) {
      throw failure(
          module
              + " "
              + version
              + " is published, and its API is different now:\n  "
              + String.join("\n  ", differences)
              + "\nRaise the version in "
              + module
              + "/build.gradle.kts.");
    }
  }

  private static List<String> differences(List<String> published, List<String> current) {
    var differences = new ArrayList<String>();
    published.stream()
        .filter(line -> !current.contains(line))
        .map("- "::concat)
        .forEach(differences::add);
    current.stream()
        .filter(line -> !published.contains(line))
        .map("+ "::concat)
        .forEach(differences::add);
    return differences;
  }

  private GradleException failure(String message) {
    return new GradleException(getName() + ": " + message);
  }
}
