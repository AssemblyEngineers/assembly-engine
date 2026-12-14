package org.assemblyengine.build.modules;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.build.findings.Finding;
import org.assemblyengine.build.findings.Findings;
import org.gradle.api.DefaultTask;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;

/// Fails when the module table lists a module that is not a project of the build, so the table
/// cannot drift from the code.
public abstract class ModuleTableListCheck extends DefaultTask {
  /// The table file.
  @InputFile
  @PathSensitive(PathSensitivity.NONE)
  public abstract RegularFileProperty getTable();

  /// The names of the build's engine modules.
  @Input
  public abstract ListProperty<String> getProjects();

  /// Runs the check.
  @TaskAction
  public void check() throws IOException {
    ModuleTable table =
        ModuleTable.parse(
            Files.readString(getTable().get().getAsFile().toPath(), StandardCharsets.UTF_8));
    var findings = new ArrayList<Finding>();

    for (String listed : table.modules()) {
      if (!getProjects().get().contains(listed)) {
        findings.add(
            new Finding(
                "module-table.txt", 0, listed + " is listed but is not a project of the build"));
      }
    }

    Findings.failIfAny("moduleTableCheck", List.copyOf(findings));
  }
}
