package org.assemblyengine.engine.assetbuild;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.engine.command.AssetsRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins which files of the mods folder are mods: files directly in it that end in `.jar` in
/// lowercase and do not start with a dot, in code point order of their names, and not a folder that
/// has such a name; and how a mod is named in a finding.
class ModsFolderTest {
  @TempDir Path site;

  private static AssetsRequest request(String mods) {
    return new AssetsRequest("1.20.1", "client.jar", Optional.of(mods), List.of(), "out.zip");
  }

  @Test
  void theModsAreTheLowercaseJarFilesWithoutADotInCodePointOrder() throws IOException {
    Path mods = Files.createDirectories(site.resolve("mods"));
    for (String name :
        List.of("z.jar", "a.jar", "B.jar", "x.JAR", ".h.jar", "y.zip", "notes.txt")) {
      Files.writeString(mods.resolve(name), name);
    }
    Files.createDirectories(mods.resolve("d.jar"));
    Files.createDirectories(mods.resolve("sub"));
    Files.writeString(mods.resolve("sub").resolve("inner.jar"), "inner");

    ModsFolder folder = ModsFolder.list(site, request("mods"));

    assertTrue(folder.exists());
    assertEquals(List.of("B.jar", "a.jar", "z.jar"), folder.jars());
  }

  @Test
  void theNamesAreOrderedByCodePointAndNotByTheUnitsOfUtf16() throws IOException {
    Path mods = Files.createDirectories(site.resolve("mods"));
    // U+FF5E is above the surrogates in UTF-16 order and below U+1D49C, which is two units of the
    // surrogates, so the two orders disagree.
    String bmp = "～.jar";
    String astral = new String(Character.toChars(0x1D49C)) + ".jar";
    try {
      Files.writeString(mods.resolve(astral), "astral");
      Files.writeString(mods.resolve(bmp), "bmp");
    } catch (InvalidPathException e) {
      assumeTrue(false, "this machine's file names hold no such characters");
    }

    assertEquals(List.of(bmp, astral), ModsFolder.list(site, request("mods")).jars());
  }

  @Test
  void aPathThatIsNoFolderIsMissingAndListsNothing() throws IOException {
    Files.writeString(site.resolve("mods.txt"), "a file");

    for (String path : List.of("mods.txt", "nowhere")) {
      ModsFolder folder = ModsFolder.list(site, request(path));

      assertFalse(folder.exists(), path);
      assertEquals(List.of(), folder.jars(), path);
    }
  }

  @Test
  void aRequestWithoutModsHasNoMissingFolderEither() throws IOException {
    var request = new AssetsRequest("1.20.1", "client.jar", Optional.empty(), List.of(), "out.zip");

    ModsFolder folder = ModsFolder.list(site, request);

    assertTrue(folder.exists());
    assertEquals(List.of(), folder.jars());
  }

  @Test
  void aModIsNamedByTheFolderAsGivenASlashUnlessItEndsInOneAndTheFileName() throws IOException {
    Files.createDirectories(site.resolve("mods"));

    assertEquals("mods/a.jar", ModsFolder.list(site, request("mods")).nameOf("a.jar"));
    assertEquals("mods/a.jar", ModsFolder.list(site, request("mods/")).nameOf("a.jar"));
    assertEquals("./mods/a.jar", ModsFolder.list(site, request("./mods")).nameOf("a.jar"));
  }
}
