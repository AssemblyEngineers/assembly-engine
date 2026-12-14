package org.assemblyengine.build;

import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.eclipse.jdt.core.compiler.batch.BatchCompiler;

/// Compiles sources with the Eclipse compiler, the compiler the editor's Java server uses, under
/// the repository's committed editor preferences, and reports every problem it finds.
///
/// The class files are discarded and annotation processors do not run: this is a diagnostics run
/// only. Every severity counts, because the preferences already hold the policy for what the editor
/// reports, so there is no list of accepted problems here.
///
/// The convention plugins run it in process. The build-logic build cannot apply its own plugins, so
/// its build script runs [#main] on its own sources.
public final class EclipseDiagnostics {
  // The arguments of main that come before the source files.
  private static final int FIXED_ARGUMENTS = 7;

  /// What to compile and against what.
  ///
  /// `annotationClasspath` is the classpath of the project's main sources, which decides the null
  /// annotations for every source set of the project, as the editor decides them once per project
  /// from the classpath without its test entries. `modular` puts the classpath on the module path,
  /// for sources that hold a `module-info.java`. `options` are further compiler arguments, and
  /// `workDirectory` is where the merged preferences are written.
  record Request(
      List<Path> sources,
      List<Path> classpath,
      List<Path> annotationClasspath,
      boolean modular,
      int release,
      List<String> options,
      Path preferences,
      Path workDirectory) {}

  private EclipseDiagnostics() {}

  /// Compiles the request and returns the compiler's output, which is empty when it found no
  /// problem of any severity.
  static String run(Request request) throws IOException {
    var output = new StringWriter();
    var writer = new PrintWriter(output);
    boolean compiled =
        BatchCompiler.compile(arguments(request).toArray(String[]::new), writer, writer, null);
    writer.flush();

    if (!compiled && output.toString().isBlank()) {
      return "the Eclipse compiler failed without a message";
    }

    return output.toString();
  }

  /// Runs the compiler on the sources the arguments name, deleting the stamp first and writing it
  /// when nothing was reported, so that a failed run leaves no stamp for Gradle to trust.
  ///
  /// The arguments are the stamp file, the preferences file, the work directory, the release,
  /// `true` when the classpath goes on the module path, the classpath that decides the null
  /// annotations, the classpath, and then the source files.
  public static void main(String[] arguments) throws IOException {
    Path stamp = Path.of(arguments[0]);
    var request =
        new Request(
            Stream.of(arguments).skip(FIXED_ARGUMENTS).map(Path::of).toList(),
            paths(arguments[6]),
            paths(arguments[5]),
            Boolean.parseBoolean(arguments[4]),
            Integer.parseInt(arguments[3]),
            List.of(),
            Path.of(arguments[1]),
            Path.of(arguments[2]));

    Files.deleteIfExists(stamp);
    String report = run(request);
    if (!report.isBlank()) {
      System.err.println(report);
      System.exit(1);
    }

    Files.createDirectories(stamp.getParent());
    Files.writeString(stamp, "passed\n", StandardCharsets.UTF_8);
  }

  private static List<String> arguments(Request request) throws IOException {
    var arguments = new ArrayList<String>();
    arguments.addAll(List.of("--release", Integer.toString(request.release())));
    arguments.addAll(List.of("-encoding", "UTF-8", "-d", "none", "-proc:none"));
    arguments.addAll(request.options());

    var classpath = request.classpath().stream().filter(Files::exists).map(Path::toString).toList();
    arguments.addAll(List.of("-properties", preferences(request).toString()));

    if (!classpath.isEmpty()) {
      arguments.add(request.modular() ? "--module-path" : "-classpath");
      arguments.add(String.join(File.pathSeparator, classpath));
    }

    request.sources().stream().map(Path::toString).sorted().forEach(arguments::add);
    return arguments;
  }

  private static List<Path> paths(String classpath) {
    return Stream.of(classpath.split(File.pathSeparator))
        .filter(entry -> !entry.isEmpty())
        .map(Path::of)
        .toList();
  }

  // The committed preferences, plus the null analysis settings the editor's server gives a project
  // whose classpath holds null annotations. The server leaves null analysis off for any other
  // project, which is also the compiler's default.
  private static Path preferences(Request request) throws IOException {
    var annotations = NullAnnotations.onClasspath(request.annotationClasspath());
    if (annotations.isEmpty()) {
      return request.preferences();
    }

    Files.createDirectories(request.workDirectory());
    Path merged = request.workDirectory().resolve("java.prefs");
    Files.writeString(
        merged,
        Files.readString(request.preferences()) + "\n" + annotations.get().preferences(),
        StandardCharsets.UTF_8);
    return merged;
  }
}
