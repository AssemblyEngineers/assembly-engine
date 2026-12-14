package org.assemblyengine.build;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.zip.ZipFile;

/// The null annotations the editor's Java server turns null analysis on with for a project, chosen
/// the way the server chooses them: for each kind it takes the first name in the client's list
/// whose class is on the project's classpath. When one of the three kinds has none, null analysis
/// stays off for the project, except that a project with a `NonNull` and a `Nullable` and no
/// `NonNullByDefault` gets the Eclipse `NonNullByDefault` name, as the server does.
///
/// The lists are the Java extension's defaults, in its order, and the repository's workspace
/// settings do not change them.
record NullAnnotations(String nonNull, String nullable, String nonNullByDefault) {
  private static final List<String> NON_NULL =
      List.of(
          "javax.annotation.Nonnull",
          "org.eclipse.jdt.annotation.NonNull",
          "org.springframework.lang.NonNull",
          "org.jspecify.annotations.NonNull");
  private static final List<String> NULLABLE =
      List.of(
          "javax.annotation.Nullable",
          "org.eclipse.jdt.annotation.Nullable",
          "org.springframework.lang.Nullable",
          "org.jspecify.annotations.Nullable");
  private static final List<String> NON_NULL_BY_DEFAULT =
      List.of(
          "javax.annotation.ParametersAreNonnullByDefault",
          "org.eclipse.jdt.annotation.NonNullByDefault",
          "org.springframework.lang.NonNullApi",
          "org.jspecify.annotations.NullMarked");
  private static final String FALLBACK_NON_NULL_BY_DEFAULT = "org.eclipse.jdt.annotation.NonNullByDefault";

  /// The annotations the classpath implies, or empty when the server leaves null analysis off.
  static Optional<NullAnnotations> onClasspath(List<Path> classpath) throws IOException {
    Optional<String> nonNull = firstOnClasspath(NON_NULL, classpath);
    Optional<String> nullable = firstOnClasspath(NULLABLE, classpath);
    Optional<String> nonNullByDefault = firstOnClasspath(NON_NULL_BY_DEFAULT, classpath);

    if (nonNullByDefault.isEmpty() && nonNull.isPresent() && nullable.isPresent()) {
      nonNullByDefault = Optional.of(FALLBACK_NON_NULL_BY_DEFAULT);
    }

    if (nonNull.isEmpty() || nullable.isEmpty() || nonNullByDefault.isEmpty()) {
      return Optional.empty();
    }

    return Optional.of(new NullAnnotations(nonNull.get(), nullable.get(), nonNullByDefault.get()));
  }

  /// The compiler preferences the server sets on a project with null analysis on: the three
  /// annotation names and the null problems it raises to warnings.
  String preferences() {
    return """
        org.eclipse.jdt.core.compiler.annotation.nullanalysis=enabled
        org.eclipse.jdt.core.compiler.annotation.nonnull=%s
        org.eclipse.jdt.core.compiler.annotation.nullable=%s
        org.eclipse.jdt.core.compiler.annotation.nonnullbydefault=%s
        org.eclipse.jdt.core.compiler.problem.nullReference=warning
        org.eclipse.jdt.core.compiler.problem.potentialNullReference=warning
        org.eclipse.jdt.core.compiler.problem.nullSpecViolation=warning
        org.eclipse.jdt.core.compiler.problem.nullAnnotationInferenceConflict=warning
        org.eclipse.jdt.core.compiler.annotation.missingNonNullByDefaultAnnotation=ignore
        org.eclipse.jdt.core.compiler.problem.syntacticNullAnalysisForFields=enabled
        """
        .formatted(nonNull, nullable, nonNullByDefault);
  }

  private static Optional<String> firstOnClasspath(List<String> names, List<Path> classpath) throws IOException {
    for (String name : names) {
      if (holds(classpath, name.replace('.', '/') + ".class")) {
        return Optional.of(name);
      }
    }

    return Optional.empty();
  }

  private static boolean holds(List<Path> classpath, String classFile) throws IOException {
    for (Path entry : classpath) {
      if (Files.isDirectory(entry) ? Files.isRegularFile(entry.resolve(classFile)) : inArchive(entry, classFile)) {
        return true;
      }
    }

    return false;
  }

  private static boolean inArchive(Path entry, String classFile) throws IOException {
    String name = entry.getFileName().toString();
    if (!Files.isRegularFile(entry) || !(name.endsWith(".jar") || name.endsWith(".zip"))) {
      return false;
    }

    try (var archive = new ZipFile(entry.toFile())) {
      return archive.getEntry(classFile) != null;
    }
  }
}
