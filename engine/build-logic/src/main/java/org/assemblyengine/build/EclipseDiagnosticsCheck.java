package org.assemblyengine.build;

import java.io.File;
import java.io.IOException;
import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Classpath;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.SkipWhenEmpty;
import org.gradle.api.tasks.TaskAction;

/// Compiles one source set with the Eclipse compiler under the repository's editor preferences and
/// fails on any problem it reports (`EclipseDiagnostics`). A source set with no Java files has
/// nothing to compile and is skipped.
public abstract class EclipseDiagnosticsCheck extends DefaultTask {
  /// The Java source files of the source set.
  @InputFiles
  @SkipWhenEmpty
  @PathSensitive(PathSensitivity.RELATIVE)
  public abstract ConfigurableFileCollection getSources();

  /// What the source set compiles against: libraries and the classes of the source sets and modules
  /// it depends on.
  @Classpath
  public abstract ConfigurableFileCollection getClasspath();

  /// The classpath of the project's main sources, which decides the null annotations for every
  /// source set of the project.
  @Classpath
  public abstract ConfigurableFileCollection getAnnotationClasspath();

  /// The editor's compiler preferences, which the compiler reads as its problem settings.
  @InputFile
  @PathSensitive(PathSensitivity.NONE)
  public abstract RegularFileProperty getPreferences();

  /// The `--release` level the source set compiles for.
  @Input
  public abstract Property<Integer> getRelease();

  /// True when the sources hold a `module-info.java`, so the dependencies go on the module path.
  @Input
  public abstract Property<Boolean> getModular();

  /// Further compiler arguments.
  @Input
  public abstract ListProperty<String> getOptions();

  /// Compiles the sources and fails with the compiler's output when it reports anything.
  @TaskAction
  public void check() throws IOException {
    var request =
        new EclipseDiagnostics.Request(
            getSources().getFiles().stream().map(File::toPath).toList(),
            getClasspath().getFiles().stream().map(File::toPath).toList(),
            getAnnotationClasspath().getFiles().stream().map(File::toPath).toList(),
            getModular().get(),
            getRelease().get(),
            getOptions().get(),
            getPreferences().get().getAsFile().toPath(),
            getTemporaryDir().toPath());
    String report = EclipseDiagnostics.run(request);

    if (!report.isBlank()) {
      throw new GradleException(getName() + ": the Eclipse compiler reported problems\n" + report);
    }
  }
}
