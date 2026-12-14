package org.assemblyengine.build;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Checks that the null annotations come from the classpath the way the editor's Java server
/// chooses them: the first name of each kind in the client's list, wherever on the classpath it is.
class NullAnnotationsTest {
  private static final String JSPECIFY_NON_NULL = "org.jspecify.annotations.NonNull";
  private static final String JSPECIFY_NULLABLE = "org.jspecify.annotations.Nullable";
  private static final String JSPECIFY_NULL_MARKED = "org.jspecify.annotations.NullMarked";
  private static final String JAVAX_NONNULL = "javax.annotation.Nonnull";
  private static final String JAVAX_NULLABLE = "javax.annotation.Nullable";
  private static final String JAVAX_BY_DEFAULT = "javax.annotation.ParametersAreNonnullByDefault";
  private static final String ECLIPSE_NON_NULL = "org.eclipse.jdt.annotation.NonNull";
  private static final String ECLIPSE_NULLABLE = "org.eclipse.jdt.annotation.Nullable";
  private static final String ECLIPSE_BY_DEFAULT = "org.eclipse.jdt.annotation.NonNullByDefault";

  @TempDir Path temp;

  @Test
  void aProjectWithOnlyJspecifyGetsTheJspecifyNames() throws IOException {
    Path jspecify =
        jar("jspecify-1.0.0.jar", JSPECIFY_NON_NULL, JSPECIFY_NULLABLE, JSPECIFY_NULL_MARKED);

    assertEquals(
        Optional.of(
            new NullAnnotations(JSPECIFY_NON_NULL, JSPECIFY_NULLABLE, JSPECIFY_NULL_MARKED)),
        NullAnnotations.onClasspath(List.of(jspecify)));
  }

  @Test
  void aNameEarlierInTheClientListWinsWhateverTheJarIsCalled() throws IOException {
    Path jspecify =
        jar("jspecify-1.0.0.jar", JSPECIFY_NON_NULL, JSPECIFY_NULLABLE, JSPECIFY_NULL_MARKED);
    Path other = jar("gradle-api-9.8.1.jar", JAVAX_NONNULL, JAVAX_NULLABLE, JAVAX_BY_DEFAULT);

    // The server's order is the client's list, not the classpath's: javax comes first in the list.
    assertEquals(
        Optional.of(new NullAnnotations(JAVAX_NONNULL, JAVAX_NULLABLE, JAVAX_BY_DEFAULT)),
        NullAnnotations.onClasspath(List.of(jspecify, other)));
  }

  @Test
  void eachKindIsChosenOnItsOwn() throws IOException {
    Path mixed = jar("mixed.jar", JAVAX_NONNULL, ECLIPSE_NULLABLE, JSPECIFY_NULL_MARKED);

    assertEquals(
        Optional.of(new NullAnnotations(JAVAX_NONNULL, ECLIPSE_NULLABLE, JSPECIFY_NULL_MARKED)),
        NullAnnotations.onClasspath(List.of(mixed)));
  }

  @Test
  void aMissingNonNullByDefaultFallsBackToTheEclipseNameOnlyWithTheOtherTwo() throws IOException {
    Path both = jar("both.jar", ECLIPSE_NON_NULL, ECLIPSE_NULLABLE);
    Path nonNullOnly = jar("nonnull-only.jar", ECLIPSE_NON_NULL);

    assertEquals(
        Optional.of(new NullAnnotations(ECLIPSE_NON_NULL, ECLIPSE_NULLABLE, ECLIPSE_BY_DEFAULT)),
        NullAnnotations.onClasspath(List.of(both)));
    assertEquals(Optional.empty(), NullAnnotations.onClasspath(List.of(nonNullOnly)));
  }

  @Test
  void aClassDirectoryCountsAndAClasspathWithoutTheAnnotationsLeavesAnalysisOff()
      throws IOException {
    Path directory = temp.resolve("classes");
    for (String name : List.of(JSPECIFY_NON_NULL, JSPECIFY_NULLABLE, JSPECIFY_NULL_MARKED)) {
      Path file = directory.resolve(name.replace('.', '/') + ".class");
      Files.createDirectories(file.getParent());
      Files.write(file, new byte[0]);
    }

    assertTrue(NullAnnotations.onClasspath(List.of(directory)).isPresent());
    assertEquals(
        Optional.empty(), NullAnnotations.onClasspath(List.of(jar("empty.jar", "other.Thing"))));
    assertEquals(
        Optional.empty(), NullAnnotations.onClasspath(List.of(temp.resolve("missing.jar"))));
  }

  @Test
  void thePreferencesTurnOnEveryNullCheckTheServerTurnsOn() {
    String preferences =
        new NullAnnotations(JAVAX_NONNULL, JAVAX_NULLABLE, JAVAX_BY_DEFAULT).preferences();

    for (String line :
        List.of(
            "org.eclipse.jdt.core.compiler.annotation.nullanalysis=enabled",
            "org.eclipse.jdt.core.compiler.annotation.nonnull=javax.annotation.Nonnull",
            "org.eclipse.jdt.core.compiler.annotation.nullable=javax.annotation.Nullable",
            "org.eclipse.jdt.core.compiler.annotation.nonnullbydefault=javax.annotation.ParametersAreNonnullByDefault",
            "org.eclipse.jdt.core.compiler.problem.nullReference=warning",
            "org.eclipse.jdt.core.compiler.problem.potentialNullReference=warning",
            "org.eclipse.jdt.core.compiler.problem.nullSpecViolation=warning",
            "org.eclipse.jdt.core.compiler.problem.nullAnnotationInferenceConflict=warning",
            "org.eclipse.jdt.core.compiler.annotation.missingNonNullByDefaultAnnotation=ignore",
            "org.eclipse.jdt.core.compiler.problem.syntacticNullAnalysisForFields=enabled")) {
      assertTrue(preferences.lines().anyMatch(line::equals), line + " in " + preferences);
    }
  }

  private Path jar(String name, String... classes) throws IOException {
    Path jar = temp.resolve(name);
    try (OutputStream file = Files.newOutputStream(jar);
        var archive = new ZipOutputStream(file)) {
      for (String type : classes) {
        archive.putNextEntry(new ZipEntry(type.replace('.', '/') + ".class"));
        archive.closeEntry();
      }
    }

    return jar;
  }
}
