package org.assemblyengine.build.api;

import java.io.IOException;
import java.lang.module.ModuleDescriptor.Version;
import java.nio.file.Files;
import java.nio.file.Path;
import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputDirectory;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;
import org.gradle.work.DisableCachingByDefault;

/// Records a module's API under its version, before that version is published. It never rewrites a
/// version that is already recorded, since the record could then follow a change to a published
/// API.
@DisableCachingByDefault(because = "It writes a source file that depends on what the file held.")
public abstract class RecordPublishedApi extends DefaultTask {
  /// The module's compiled classes.
  @InputDirectory
  @PathSensitive(PathSensitivity.RELATIVE)
  public abstract DirectoryProperty getClasses();

  /// The record to write. Not an output, so that the task runs whenever it is asked for.
  @Internal
  public abstract RegularFileProperty getRecord();

  /// The version the module has now.
  @Input
  public abstract Property<String> getModuleVersion();

  /// Writes the record.
  @TaskAction
  public void write() throws IOException {
    Path file = getRecord().get().getAsFile().toPath();
    var current =
        new ApiRecord(
            Version.parse(getModuleVersion().get()),
            ApiSurface.read(getClasses().get().getAsFile().toPath()));

    if (Files.exists(file)) {
      ApiRecord recorded = ApiRecord.read(file);
      if (recorded.equals(current)) return;
      if (current.version().compareTo(recorded.version()) <= 0) {
        throw new GradleException(
            getName()
                + ": "
                + file.getFileName()
                + " already records version "
                + recorded.version()
                + ". Raise the version above it first.");
      }
    }
    current.write(file);
  }
}
