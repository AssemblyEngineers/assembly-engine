package org.assemblyengine.build;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.util.List;
import javax.inject.Inject;
import org.assemblyengine.build.fixtures.FixtureJars;
import org.gradle.api.DefaultTask;
import org.gradle.api.Project;
import org.gradle.api.Task;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.Directory;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.FileCollection;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.provider.Provider;
import org.gradle.api.tasks.Classpath;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.LocalState;
import org.gradle.api.tasks.Nested;
import org.gradle.api.tasks.OutputDirectory;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;
import org.gradle.jvm.toolchain.JavaLauncher;
import org.gradle.process.ExecOperations;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.ObjectMapper;

/// Builds the complete fixture view and test resource archives with the selected Java compiler.
public abstract class FixtureJarsGenerate extends DefaultTask {
  /// The checkout containing the manifest and its repository-relative inputs.
  @Internal
  public abstract DirectoryProperty getRepository();

  /// Every source, resource, retained archive and fixture copied into the generated view.
  @InputFiles
  @PathSensitive(PathSensitivity.RELATIVE)
  public abstract ConfigurableFileCollection getSourceFiles();

  /// The materializer and its JSON reader, fingerprinted independently of fixture source inputs.
  @Classpath
  public abstract ConfigurableFileCollection getGeneratorClasspath();

  /// The Java runtime whose compiler creates fixture classes.
  @Nested
  public abstract Property<JavaLauncher> getJavaLauncher();

  /// Compiler implementation bytes and version metadata, including patch-level changes.
  @InputFiles
  @PathSensitive(PathSensitivity.RELATIVE)
  public FileCollection getToolchainFiles() {
    var home = getJavaLauncher().get().getMetadata().getInstallationPath();
    return getProject()
        .files(
            home.file("release"),
            home.file("lib/modules"),
            home.file("bin/java"),
            home.file("bin/javac"));
  }

  /// The full generated fixture tree.
  @OutputDirectory
  public abstract DirectoryProperty getFixtureRoot();

  /// The generated barrier and positions resources beside the fixture tree.
  @OutputDirectory
  public abstract DirectoryProperty getTestResources();

  /// Evidence that the complete inventory was produced successfully.
  @OutputFile
  public abstract RegularFileProperty getPassed();

  /// Private compilation outputs, never reused as generated fixture inputs.
  @LocalState
  public abstract DirectoryProperty getWork();

  @Inject
  protected abstract ExecOperations getExecOperations();

  /// Runs materialization in the selected toolchain rather than the Gradle daemon's runtime.
  @TaskAction
  public void generate() throws IOException {
    Files.deleteIfExists(getPassed().get().getAsFile().toPath());
    getExecOperations()
        .javaexec(spec -> {
          spec.setExecutable(getJavaLauncher().get().getExecutablePath().getAsFile());
          spec.setClasspath(getGeneratorClasspath());
          spec.getMainClass().set(FixtureJars.class.getName());
          spec.args(
              getRepository().get().getAsFile(),
              getFixtureRoot().get().getAsFile(),
              getWork().get().getAsFile());
        })
        .assertNormalExitValue();
  }

  /// The runtime libraries needed by the materializer when the plugin runs from classes or a jar.
  static List<File> runtimeClasspath() {
    return List.of(
        location(FixtureJars.class),
        location(ObjectMapper.class),
        location(JsonFactory.class),
        location(JsonProperty.class));
  }

  private static File location(Class<?> type) {
    try {
      return new File(type.getProtectionDomain().getCodeSource().getLocation().toURI());
    } catch (URISyntaxException e) {
      throw new IllegalStateException("invalid runtime location for " + type.getName(), e);
    }
  }

  /// Selects either the producer's output or an explicitly supplied already-materialized view.
  static Provider<Directory> fixtureRoot(Project project) {
    Project root = project.getRootProject();
    var supplied = root.getProviders().gradleProperty("assembly.fixtureRoot");
    if (supplied.isPresent()) {
      return root.getLayout().dir(supplied.map(root::file));
    }
    return root.getTasks()
        .named("fixtureJars", FixtureJarsGenerate.class)
        .flatMap(FixtureJarsGenerate::getFixtureRoot);
  }

  /// Declares link identity as well as followed file bytes for a fixture consumer.
  static void declareFixtureLinks(Task task, Provider<Directory> root) {
    // Scalar content inputs do not establish task dependencies. Order their read explicitly,
    // while retaining the producer-backed directory for the consumer's declared file inputs.
    Project project = task.getProject().getRootProject();
    if (!project.getProviders().gradleProperty("assembly.fixtureRoot").isPresent()) {
      task.dependsOn(project.getTasks().named("fixtureJars", FixtureJarsGenerate.class));
    }
    task.getInputs()
        .property(
            "fixtureSymbolicLinks", root.map(directory -> symbolicLinks(directory, List.of(""))));
  }

  /// Captures link targets without following links out of declared source trees.
  static List<String> symbolicLinks(Directory directory, List<String> trees) {
    var base = directory.getAsFile().toPath();
    return SymbolicLinks.find(base, trees).stream()
        .map(relative -> {
          try {
            return relative + "=" + Files.readSymbolicLink(base.resolve(relative));
          } catch (IOException e) {
            throw new UncheckedIOException(e);
          }
        })
        .toList();
  }
}
