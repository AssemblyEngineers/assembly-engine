package org.assemblyengine.build;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.tools.ToolProvider;
import org.eclipse.jdt.core.compiler.batch.BatchCompiler;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Runs the Eclipse compiler wrapper directly: the null analysis a classpath implies, and the
/// command line the `build-logic` build script drives, whose exit status is the only way its gates
/// fail.
class EclipseDiagnosticsTest {
  private static final Path PREFERENCES =
      Path.of(System.getProperty("assembly.engineDir")).getParent().resolve(".vscode/java.prefs");

  private static final String POTENTIAL_NULL =
      """
      package sample;

      /// A sample.
      final class Sample {
        int length(boolean empty) {
          String value = empty ? null : "a";
          return value.length();
        }
      }
      """;

  private static final String UNUSED_IMPORT =
      "package sample;\n\nimport java.util.List;\n\n/// A sample.\nfinal class Sample {}\n";

  private static final String CLEAN = "package sample;\n\n/// A sample.\nfinal class Sample {}\n";

  @TempDir Path temp;

  @Test
  void aPotentialNullDereferenceFailsWhenTheProjectHasNullAnnotations() throws IOException {
    Path source = write("src/Sample.java", POTENTIAL_NULL);
    Path annotations = annotations();

    String report =
        EclipseDiagnostics.run(request(source, List.of(annotations), List.of(annotations)));

    assertTrue(report.contains("Potential null pointer access"), report);
  }

  @Test
  void theAnnotationsComeFromTheProjectClasspathNotFromTheSourceSetsOwn() throws IOException {
    Path source = write("src/Sample.java", POTENTIAL_NULL);
    Path annotations = annotations();

    // A source set whose own classpath holds the annotations still follows its project: with none
    // on the project's classpath, null analysis is off, as the editor leaves it.
    String report = EclipseDiagnostics.run(request(source, List.of(annotations), List.of()));

    assertEquals("", report);
  }

  @Test
  void aProjectWithoutNullAnnotationsKeepsNullAnalysisOff() throws IOException {
    Path source = write("src/Sample.java", POTENTIAL_NULL);

    String report = EclipseDiagnostics.run(request(source, List.of(), List.of()));

    assertEquals("", report);
  }

  @Test
  void theCommandLineFailsOnAProblemAndRemovesTheStamp() throws Exception {
    Path source = write("src/Sample.java", UNUSED_IMPORT);
    Path stamp = write("gates/stamp.passed", "passed\n");

    Process process = main(stamp, source);
    String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);

    assertEquals(1, process.waitFor(), output);
    assertTrue(output.contains("The import java.util.List is never used"), output);
    assertFalse(Files.exists(stamp), "a failed run leaves no stamp");
  }

  @Test
  void theCommandLineWritesTheStampWhenNothingIsReported() throws Exception {
    Path source = write("src/Sample.java", CLEAN);
    Path stamp = temp.resolve("gates/stamp.passed");

    Process process = main(stamp, source);
    String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);

    assertEquals(0, process.waitFor(), output);
    assertEquals("passed\n", Files.readString(stamp));
  }

  private EclipseDiagnostics.Request request(
      Path source, List<Path> classpath, List<Path> annotationClasspath) {
    return new EclipseDiagnostics.Request(
        List.of(source),
        classpath,
        annotationClasspath,
        false,
        25,
        List.of(),
        PREFERENCES,
        temp.resolve("work"));
  }

  // Compiles stand-ins for the annotations a project may carry, named as the editor's list names
  // them.
  private Path annotations() throws IOException {
    Path directory = temp.resolve("annotations");
    var files = new ArrayList<String>();
    for (String name : List.of("Nonnull", "Nullable", "ParametersAreNonnullByDefault")) {
      files.add(
          write(
                  "annotation-sources/javax/annotation/" + name + ".java",
                  "package javax.annotation;\npublic @interface " + name + " {}\n")
              .toString());
    }

    Files.createDirectories(directory);
    var compiler = ToolProvider.getSystemJavaCompiler();
    var arguments = new ArrayList<>(List.of("-d", directory.toString()));
    arguments.addAll(files);
    assertEquals(0, compiler.run(null, null, null, arguments.toArray(String[]::new)));
    return directory;
  }

  private Process main(Path stamp, Path source) throws IOException, URISyntaxException {
    Path classes =
        Path.of(
            EclipseDiagnostics.class.getProtectionDomain().getCodeSource().getLocation().toURI());
    Path ecj =
        Path.of(BatchCompiler.class.getProtectionDomain().getCodeSource().getLocation().toURI());
    var command =
        List.of(
            Path.of(System.getProperty("java.home"), "bin", "java").toString(),
            "-cp",
            classes + File.pathSeparator + ecj,
            EclipseDiagnostics.class.getName(),
            stamp.toString(),
            PREFERENCES.toString(),
            temp.resolve("work").toString(),
            "25",
            "false",
            "",
            "",
            source.toString());

    return new ProcessBuilder(command).redirectErrorStream(true).start();
  }

  private Path write(String relative, String content) throws IOException {
    Path path = temp.resolve(relative);
    Files.createDirectories(path.getParent());
    return Files.writeString(path, content, StandardCharsets.UTF_8);
  }
}
