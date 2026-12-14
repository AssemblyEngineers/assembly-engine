package org.assemblyengine.build.modules;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import org.assemblyengine.build.findings.Finding;
import org.assemblyengine.build.findings.Findings;
import org.gradle.api.DefaultTask;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;

/// Fails when a module depends on a module the table does not allow, uses a Minecraft or Fabric
/// coordinate outside the version modules, or lacks a correct `module-info.java`.
public abstract class ModuleTableCheck extends DefaultTask {
  /// The table file, `module-table.txt`.
  @InputFile
  @PathSensitive(PathSensitivity.NONE)
  public abstract RegularFileProperty getTable();

  /// The project name.
  @Input
  public abstract Property<String> getModule();

  /// Whether this is a version module.
  @Input
  public abstract Property<Boolean> getVersionModule();

  /// Direct project dependencies of the main classpaths.
  @Input
  public abstract ListProperty<String> getMainProjectEdges();

  /// Direct project dependencies of the test and conformance classpaths.
  @Input
  public abstract ListProperty<String> getTestProjectEdges();

  /// Every external `group:name` on any classpath, transitively.
  @Input
  public abstract ListProperty<String> getExternalCoordinates();

  /// The module's `module-info.java`, when it has one.
  @InputFile
  @Optional
  @PathSensitive(PathSensitivity.NONE)
  public abstract RegularFileProperty getModuleInfo();

  /// Runs the check.
  @TaskAction
  public void check() throws IOException {
    ModuleTable table =
        ModuleTable.parse(
            Files.readString(getTable().get().getAsFile().toPath(), StandardCharsets.UTF_8));
    var moduleInfo =
        getModuleInfo().isPresent()
            ? java.util.Optional.of(
                Files.readString(
                    getModuleInfo().get().getAsFile().toPath(), StandardCharsets.UTF_8))
            : java.util.Optional.<String>empty();
    var facts =
        new ModuleTable.ModuleFacts(
            getModule().get(),
            getVersionModule().get(),
            getMainProjectEdges().get(),
            getTestProjectEdges().get(),
            getExternalCoordinates().get(),
            moduleInfo);

    List<Finding> findings = table.check(facts);
    Findings.failIfAny("moduleTableCheck for " + getModule().get(), findings);
  }
}
