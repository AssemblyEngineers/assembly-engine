package org.assemblyengine.engine.assetbuild;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.engine.command.AssetsRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins when the output is an input: it is the client jar or any one of the packs by the file the
/// paths lead to, through a link or not, or a file with a mod's name in the mods folder, and a path
/// that leads to no file yet is placed by its folder and its name.
class OutputGuardTest {
  @TempDir Path site;

  private boolean collides(List<String> packs, String out) throws IOException {
    var request = new AssetsRequest("1.20.1", "client.jar", Optional.empty(), packs, out);
    return OutputGuard.collides(site, request);
  }

  private boolean collidesWithMods(String mods, String out) throws IOException {
    var request = new AssetsRequest("1.20.1", "client.jar", Optional.of(mods), List.of(), out);
    return OutputGuard.collides(site, request);
  }

  private void link(String name, String target) throws IOException {
    try {
      Files.createSymbolicLink(site.resolve(name), Path.of(target));
    } catch (UnsupportedOperationException | IOException e) {
      assumeTrue(false, "this machine makes no symbolic links");
    }
  }

  @Test
  void anOutThatIsALinkToTheClientIsTheClient() throws IOException {
    Files.writeString(site.resolve("client.jar"), "client");
    link("link.jar", "client.jar");

    assertTrue(collides(List.of(), "link.jar"));
  }

  @Test
  void anOutThatIsALinkToAnyPackIsThatPackWhicheverItIs() throws IOException {
    Files.writeString(site.resolve("client.jar"), "client");
    Files.writeString(site.resolve("one.zip"), "one");
    Files.writeString(site.resolve("two.zip"), "two");
    Files.writeString(site.resolve("three.zip"), "three");
    link("link.zip", "three.zip");
    List<String> packs = List.of("one.zip", "two.zip", "three.zip");

    assertTrue(collides(packs, "link.zip"));
    assertFalse(collides(packs, "other.zip"));
  }

  @Test
  void anOutThatLeadsToNoFileYetIsTheClientWhenTheirPlacesAreOne() throws IOException {
    Files.createDirectories(site.resolve("sub"));

    assertTrue(collides(List.of(), "sub/../client.jar"));
    assertFalse(collides(List.of(), "sub/client.jar"));
  }

  @Test
  void aFileWithAModsNameInTheModsFolderIsAModPlaceAndOneOfAnotherNameIsNot() throws IOException {
    Files.writeString(site.resolve("client.jar"), "client");
    Files.createDirectories(site.resolve("mods"));

    assertTrue(collidesWithMods("mods", "mods/out.jar"));
    assertFalse(collidesWithMods("mods", "mods/.out.jar"));
    assertFalse(collidesWithMods("mods", "mods/out.zip"));
    assertFalse(collidesWithMods("mods", "mods/sub/out.jar"));
    assertFalse(collidesWithMods("mods", "out.jar"));
    assertFalse(collidesWithMods("nowhere", "nowhere/out.jar"));
  }

  @Test
  void aFileIsJudgedByTheNameItHasWhereTheFileSystemIgnoresCase() throws IOException {
    Path mods = Files.createDirectories(site.resolve("mods"));
    Files.writeString(mods.resolve("a.jar"), "mod");
    Files.writeString(mods.resolve("note.txt"), "note");
    // Where case counts, `A.JAR` is a file of another name that is not there, and `NOTE.JAR` too.
    assumeTrue(
        Files.exists(mods.resolve("A.JAR")), "this machine's file system does not ignore case");

    // `A.JAR` names `a.jar`, which a mod loader reads, though the text `--out` gives is no mod's.
    assertTrue(collidesWithMods("mods", "mods/A.JAR"));
    // A file that is not there yet has no other name than the text gives.
    assertTrue(collidesWithMods("mods", "mods/x.jar"));
  }

  @Test
  void aLinkToAModIsThatMod() throws IOException {
    Path mods = Files.createDirectories(site.resolve("mods"));
    Files.writeString(mods.resolve("a.jar"), "mod");
    link("link.zip", "mods/a.jar");

    assertTrue(collidesWithMods("mods", "link.zip"));
  }
}
