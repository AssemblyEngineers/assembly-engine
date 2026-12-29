package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributeView;
import java.util.List;
import java.util.Set;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.core.EngineIoException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins the engine build: the fingerprint of the array of the fingerprints of each class-path
/// entry's bytes, in class-path order, with the module path's entries first.
class EngineBuildTest {
  @TempDir Path directory;

  private static String fingerprint(String text) {
    return Fingerprint.of(text.getBytes(StandardCharsets.UTF_8)).text();
  }

  private Path file(String name, String content) throws IOException {
    Path path = directory.resolve(name);
    Files.createDirectories(path.getParent());
    Files.writeString(path, content, StandardCharsets.UTF_8);
    return path;
  }

  @Test
  void anEmptyClassPathIsTheFingerprintOfTheEmptyArray() throws IOException {
    // The plan directory fixtures give this value as the build that stands for any build.
    assertEquals(fingerprint("[]"), EngineBuild.of(List.of()));
    assertEquals(
        "sha256:4f53cda18c2baa0c0354bb5f9a3ecbe5ed12ab4d8e11ba873c2f11161202b945",
        EngineBuild.of(List.of()));
  }

  @Test
  void aJarIsTheFingerprintOfItsBytesAndTheEntriesAreInClassPathOrder() throws IOException {
    Path a = file("a.jar", "first");
    Path b = file("b.jar", "second");

    assertEquals(
        fingerprint("[\"" + fingerprint("first") + "\",\"" + fingerprint("second") + "\"]"),
        EngineBuild.of(List.of(a, b)));
    assertNotEquals(EngineBuild.of(List.of(a, b)), EngineBuild.of(List.of(b, a)));
    assertNotEquals(EngineBuild.of(List.of(a, b)), EngineBuild.of(List.of(a)));
  }

  @Test
  void aDirectoryIsTheFingerprintOfItsFilesByRelativePathInCodePointOrder() throws IOException {
    file("classes/b/C.class", "c");
    file("classes/A.class", "a");
    file("classes/z.txt", "z");
    Path classes = directory.resolve("classes");

    // Code point order puts the uppercase A before the directory b, which is before z.
    String pairs =
        "[[\"A.class\",\""
            + fingerprint("a")
            + "\"],[\"b/C.class\",\""
            + fingerprint("c")
            + "\"],[\"z.txt\",\""
            + fingerprint("z")
            + "\"]]";

    assertEquals(fingerprint("[\"" + fingerprint(pairs) + "\"]"), EngineBuild.of(List.of(classes)));
  }

  @Test
  void anEntryThatDoesNotExistIsNotPartOfTheBuild() throws IOException {
    Path a = file("a.jar", "first");

    assertEquals(EngineBuild.of(List.of(a)), EngineBuild.of(List.of(directory.resolve("gone"), a)));
  }

  @Test
  void aChangeToAFileOfAnEntryChangesTheBuild() throws IOException {
    Path classes = directory.resolve("classes");
    file("classes/A.class", "a");
    String before = EngineBuild.of(List.of(classes));

    file("classes/A.class", "b");

    assertNotEquals(before, EngineBuild.of(List.of(classes)));
  }

  @Test
  void theModulePathComesBeforeTheClassPathAndAnEmptyElementIsNoEntry() {
    String separator = File.pathSeparator;

    List<Path> entries =
        EngineBuild.entries("m1.jar" + separator + "m2" + separator, separator + "c1.jar");

    assertEquals(List.of(Path.of("m1.jar"), Path.of("m2"), Path.of("c1.jar")), entries);
    assertEquals(List.of(Path.of("c1.jar")), EngineBuild.entries("", "c1.jar"));
    assertEquals(List.of(), EngineBuild.entries("", ""));
  }

  @Test
  void anEngineOnTheModulePathHasTheBuildOfItsModulesNotTheBuildOfNothing() throws IOException {
    Path module = file("mods/engine.jar", "module");
    Path exploded = file("mods/exploded/module-info.class", "info").getParent();
    String separator = File.pathSeparator;

    String build = EngineBuild.of(EngineBuild.entries(module + separator + exploded, ""));

    assertNotEquals(EngineBuild.of(List.of()), build);
    assertEquals(EngineBuild.of(List.of(module, exploded)), build);

    // Changing a module changes the build, as changing a class-path jar does.
    file("mods/engine.jar", "changed");

    assertNotEquals(build, EngineBuild.of(EngineBuild.entries(module + separator + exploded, "")));
  }

  @Test
  void theBuildOfThisJvmIsTheBuildOfItsModulePathAndClassPathEntries() throws IOException {
    List<Path> entries =
        EngineBuild.entries(
            System.getProperty("jdk.module.path", ""), System.getProperty("java.class.path", ""));

    assertEquals(EngineBuild.of(entries), EngineBuild.current());
    assertNotEquals(EngineBuild.of(List.of()), EngineBuild.current());
  }

  /// Every read makes a new string, so getting the same one twice shows that nothing was read
  /// again.
  @Test
  void theBuildOfThisJvmIsReadOnce() throws IOException {
    assertSame(EngineBuild.current(), EngineBuild.current());
  }

  @Test
  void aDirectoryEntryThatCannotBeReadIsAnIoFailureAtTheEntry() throws IOException {
    file("classes/sealed/A.class", "a");
    Path sealed = directory.resolve("classes/sealed");
    assumeTrue(Files.getFileAttributeView(sealed, PosixFileAttributeView.class) != null);
    var originalPermissions = Files.getPosixFilePermissions(sealed);
    Files.setPosixFilePermissions(sealed, Set.of());

    try {
      // A user that can read it anyway, such as root, cannot show the failure.
      assumeFalse(Files.isReadable(sealed));
      var failure =
          assertThrows(
              EngineIoException.class, () -> EngineBuild.of(List.of(directory.resolve("classes"))));

      assertEquals(directory.resolve("classes").toString(), failure.path());
    } finally {
      Files.setPosixFilePermissions(sealed, originalPermissions);
    }
  }
}
