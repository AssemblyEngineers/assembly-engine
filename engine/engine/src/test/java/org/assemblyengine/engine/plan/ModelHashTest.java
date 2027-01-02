package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.engine.core.EngineIoException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/// Pins that the model hash of a site covers every block of its design files, an `owns` block and a
/// `downgrade` block among them, so adding, changing or removing one changes the plan id and that
/// it covers the bytes of each data file a plan lists and no other file under `data/`, and the
/// design files of each locked library.
class ModelHashTest {
  private static final String SITE =
      """
      site hall {
        language = 1
        dimension = "minecraft:overworld"
        bounds = { min = [0, 0, 0] max = [15, 15, 15] }
      }
      """;
  private static final String FLOOR =
      """
      cells floor {
        box = { min = [0, 0, 0] max = [15, 0, 15] }
        block = "minecraft:stone"
      }
      """;

  @TempDir Path site;

  private Optional<String> hash(String owns) throws IOException, EngineIoException {
    Files.writeString(site.resolve("site.ae"), SITE, StandardCharsets.UTF_8);
    Files.writeString(site.resolve("floor.ae"), FLOOR + owns, StandardCharsets.UTF_8);

    return ModelHash.read(site);
  }

  private void data(String path, String content) throws IOException {
    Files.createDirectories(site.resolve(path).getParent());
    Files.writeString(site.resolve(path), content, StandardCharsets.UTF_8);
  }

  @Test
  @DisabledOnOs(
      value = OS.WINDOWS,
      disabledReason = "The test makes the design unreadable with Unix file permissions.")
  void unsafeSolvedInventoryIsRejectedBeforeOpeningAnyDesign() throws Exception {
    Path design = Files.writeString(site.resolve("site.ae"), SITE);
    Path solved = Files.createDirectories(site.resolve("data/solved"));
    Path entry = Files.createDirectory(solved.resolve("old"));
    var permissions = Files.getPosixFilePermissions(design);
    try {
      Files.setPosixFilePermissions(design, java.util.Set.of());
      assertEquals(Optional.empty(), ModelHash.read(site));
      Files.delete(entry);
      Files.createSymbolicLink(solved.resolve("route.grade"), design);
      assertEquals(Optional.empty(), ModelHash.read(site, List.of("data/solved/route.grade")));
    } finally {
      Files.setPosixFilePermissions(design, permissions);
    }
  }

  @Test
  @DisabledOnOs(
      value = OS.WINDOWS,
      disabledReason = "The test makes the files unreadable with Unix file permissions.")
  void unreadableRegularFilesRefuseReservedReplayButReportRawIoErrors() throws Exception {
    hash("");
    String solved = "data/solved/floor.grade";
    String raw = "data/grade.bin";
    data(solved, "envelope");
    data(raw, "raw");
    var listed = List.of(raw, solved);
    var expected = ModelHash.read(site, listed).orElseThrow();

    for (String name : listed) {
      Path file = site.resolve(name);
      var permissions = Files.getPosixFilePermissions(file);
      try {
        Files.setPosixFilePermissions(file, java.util.Set.of());
        if (name.equals(solved)) assertEquals(Optional.empty(), ModelHash.read(site, listed));
        else
          org.junit.jupiter.api.Assertions.assertThrows(
              EngineIoException.class, () -> ModelHash.read(site, listed));
      } finally {
        Files.setPosixFilePermissions(file, permissions);
      }
      assertEquals(Optional.of(expected), ModelHash.read(site, listed));
    }
  }

  @Test
  void changingTheObservedSolvedIdentityRefusesReplayEvenWhenTheBytesAgree() throws Exception {
    Files.writeString(site.resolve("site.ae"), SITE);
    String name = "data/solved/route.grade";
    data(name, "same");
    var inventory = org.assemblyengine.engine.language.SolvedFiles.observe(site, List.of());
    assertEquals(
        ModelHash.read(site, List.of(name)),
        ModelHash.readObserved(site, List.of(name), List.of(), inventory));
    var other = Files.writeString(site.resolve("other"), "same");
    Files.move(other, site.resolve(name), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    assertEquals(
        Optional.empty(), ModelHash.readObserved(site, List.of(name), List.of(), inventory));
  }

  @Test
  void syntaxRefusalHasNoHashAndCanonicalBytesDetermineTheHash() throws Exception {
    Files.writeString(
        site.resolve("site.ae"), "unknown name {value=\"é\"}", StandardCharsets.UTF_8);
    var expected =
        new JsonArray(List.of(pair("site.ae", canonical("unknown name {\n  value = \"é\"\n}\n"))));

    assertEquals(Optional.of(Fingerprint.of(expected).text()), ModelHash.read(site));

    Files.writeString(site.resolve("site.ae"), "@@@", StandardCharsets.UTF_8);

    assertEquals(Optional.empty(), ModelHash.read(site));
  }

  @Test
  void anOwnsBlockChangesTheModelHashWhenItIsAddedChangedOrRemoved() throws Exception {
    Optional<String> without = hash("");
    Optional<String> listing = hash("\nowns floor {\n  roles = [\"core:base\"]\n}\n");
    Optional<String> other =
        hash("\nowns floor {\n  roles = [\"core:base\", \"shapes:body\"]\n}\n");

    assertNotEquals(without, listing);
    assertNotEquals(listing, other);
    assertNotEquals(without, other);

    // Removing the block restores the hash, and its layout alone changes nothing.
    assertEquals(without, hash(""));
    assertEquals(listing, hash("\nowns   floor{\n roles=[ \"core:base\" ]\n}\n"));
  }

  @Test
  void aDowngradeBlockChangesTheModelHashWhenItIsAddedOrItsReasonChanges() throws Exception {
    Optional<String> without = hash("");
    Optional<String> downgraded =
        hash("\ndowngrade floor {\n  code = \"AE4171\"\n  reason = \"Shored up by hand.\"\n}\n");
    Optional<String> otherReason =
        hash("\ndowngrade floor {\n  code = \"AE4171\"\n  reason = \"Shored up later.\"\n}\n");

    assertNotEquals(without, downgraded);
    assertNotEquals(downgraded, otherReason);

    assertEquals(without, hash(""));
    assertEquals(
        downgraded,
        hash("\ndowngrade  floor{\n code=\"AE4171\"\n    reason  = \"Shored up by hand.\"\n}\n"));
  }

  @Test
  void aSettingsBlockChangesTheModelHashWithItsValueAndNotWithItsLayout() throws Exception {
    String block = "\nsettings transport {\n  min_radius = 48\n  max_grade_percent = 6.25\n}\n";
    Optional<String> without = hash("");
    Optional<String> written = hash(block);
    Optional<String> other = hash(block.replace("= 48", "= 49"));
    Optional<String> respelled = hash(block.replace("6.25", "25/4"));

    assertNotEquals(without, written);
    assertNotEquals(written, other);
    assertNotEquals(written, respelled);

    // Removing the block restores the hash. Layout that canonical form undoes changes nothing, nor
    // does the spelling of a decimal it reduces, but a decimal respelled as a fraction is another
    // token.
    assertEquals(without, hash(""));
    assertEquals(
        written,
        hash("\nsettings   transport{\n min_radius=48\n\n   max_grade_percent  =  6.25\n}\n"));
    assertEquals(written, hash(block.replace("6.25", "6.250")));
  }

  @Test
  void aSettingsBlockInAnotherDesignFileChangesTheModelHashAsAnyBlockDoes() throws Exception {
    String block = "\nsettings transport {\n  min_radius = 48\n}\n";
    Optional<String> together = hash(block);

    // The same block in its own file is covered at that file's path, so the hash is another.
    Files.writeString(site.resolve("site.ae"), SITE, StandardCharsets.UTF_8);
    Files.writeString(site.resolve("floor.ae"), FLOOR, StandardCharsets.UTF_8);
    Files.writeString(site.resolve("settings.ae"), block.strip() + "\n", StandardCharsets.UTF_8);
    Optional<String> apart = ModelHash.read(site);

    // Moving the block back restores the hash.
    Files.delete(site.resolve("settings.ae"));

    assertNotEquals(together, apart);
    assertEquals(together, hash(block));
  }

  @Test
  void aListedDataFileChangesTheModelHashWhenItsBytesChangeAndAnUnlistedOneDoesNot()
      throws Exception {
    Optional<String> designs = hash("");
    data("data/roads/curve.txt", "a\n");
    data("data/spare.txt", "one\n");
    List<String> listed = List.of("data/roads/curve.txt");

    Optional<String> covered = ModelHash.read(site, listed);

    assertNotEquals(designs, covered);

    // The files a plan does not list are not read, whatever they hold or whether they exist.
    assertEquals(designs, ModelHash.read(site));

    data("data/spare.txt", "two\n");
    data("data/new.txt", "added\n");

    assertEquals(covered, ModelHash.read(site, listed));

    // A change of one byte of the listed file changes the hash, and putting it back restores it.
    data("data/roads/curve.txt", "b\n");

    assertNotEquals(covered, ModelHash.read(site, listed));

    data("data/roads/curve.txt", "a\n");

    assertEquals(covered, ModelHash.read(site, listed));
  }

  @Test
  void firstSolveReplacementRemovalAndLinksChangeReplayButPrivateStoresDoNot() throws Exception {
    var before = hash("");
    String file = "data/solved/floor.grade";
    var listed = List.of(file);
    data(file, "envelope one");
    assertEquals(Optional.empty(), ModelHash.read(site));
    var accepted = ModelHash.read(site, listed);
    assertNotEquals(Optional.empty(), accepted);

    data("data/stores/fixture.test/floor", "private");
    data("data/spare.bin", "raw");
    assertEquals(accepted, ModelHash.read(site, listed));
    data(file, "envelope two");
    var replaced = ModelHash.read(site, listed);
    assertNotEquals(Optional.empty(), replaced);
    assertNotEquals(accepted, replaced);

    Files.delete(site.resolve(file));
    assertEquals(Optional.empty(), ModelHash.read(site, listed));
    assertEquals(before, ModelHash.read(site));
    Files.createSymbolicLink(site.resolve(file), site.resolve("data/spare.bin"));
    assertEquals(Optional.empty(), ModelHash.read(site, listed));
    assertEquals(Optional.empty(), ModelHash.read(site));
  }

  @Test
  void aListedDataFileTakesItsBytesAsTheyAreAndItsPathPlaceInTheOrder() throws Exception {
    hash("");
    data("data/a.txt", "x\r\n\n");
    // `database.ae` and `zeta.ae` sort around `data/a.txt` by code point.
    Files.writeString(site.resolve("database.ae"), FLOOR.replace("floor", "base"));
    Files.writeString(site.resolve("zeta.ae"), FLOOR.replace("floor", "zeta"));

    Optional<String> hash = ModelHash.read(site, List.of("data/a.txt"));

    var pairs =
        new JsonArray(
            List.of(
                pair("data/a.txt", Fingerprint.of("x\r\n\n".getBytes(StandardCharsets.UTF_8))),
                pair("database.ae", canonical(Files.readString(site.resolve("database.ae")))),
                pair("floor.ae", canonical(FLOOR)),
                pair("site.ae", canonical(SITE)),
                pair("zeta.ae", canonical(Files.readString(site.resolve("zeta.ae"))))));

    assertEquals(Optional.of(Fingerprint.of(pairs).text()), hash);
  }

  @Test
  void aListedDataFileThatIsMissingOrNotARegularFileGivesNoModelHash() throws Exception {
    hash("");
    data("data/a.txt", "x\n");
    Files.createDirectories(site.resolve("data/dir"));

    assertEquals(Optional.empty(), ModelHash.read(site, List.of("data/gone.txt")));
    assertEquals(Optional.empty(), ModelHash.read(site, List.of("data/dir")));
    assertNotEquals(Optional.empty(), ModelHash.read(site, List.of("data/a.txt")));

    Files.delete(site.resolve("data/a.txt"));

    assertEquals(Optional.empty(), ModelHash.read(site, List.of("data/a.txt")));
  }

  // The design files of a locked library are among the pairs, at their paths under
  // `.ae/libraries/`, and the files under its `data/` and of a library the lock does not lock are
  // not. A refused lock or a locked library with no directory gives no hash.
  @Test
  void aLockedLibrarysDesignFilesAreInTheModelHash() throws Exception {
    hash("");
    String library = ".ae/libraries/" + "c".repeat(64);
    String porch = FLOOR.replace("floor", "porch");
    data(library + "/porch.ae", porch);
    data(library + "/data/notes.ae", "not a design {{\n");
    data(".ae/libraries/" + "d".repeat(64) + "/stray.ae", "not a design {{\n");
    Files.writeString(
        site.resolve("ae.lock"),
        "{\"components\": {}, \"libraries\": {\"fixture.halls\": \"sha256:"
            + "c".repeat(64)
            + "\"}}",
        StandardCharsets.UTF_8);

    Optional<String> hash = ModelHash.read(site);

    var pairs =
        new JsonArray(
            List.of(
                pair(library + "/porch.ae", canonical(porch)),
                pair("floor.ae", canonical(FLOOR)),
                pair("site.ae", canonical(SITE))));

    assertEquals(Optional.of(Fingerprint.of(pairs).text()), hash);

    String solved = library + "/data/solved/porch.grade";
    data(solved, "envelope");
    assertEquals(Optional.empty(), ModelHash.read(site));
    assertNotEquals(Optional.empty(), ModelHash.read(site, List.of(solved)));
    Files.delete(site.resolve(solved));
    Files.delete(site.resolve(library + "/data/solved"));

    data(library + "/porch.ae", porch.replace("minecraft:stone", "minecraft:dirt"));

    assertNotEquals(hash, ModelHash.read(site));

    Files.delete(site.resolve(library + "/porch.ae"));
    Files.delete(site.resolve(library + "/data/notes.ae"));
    Files.delete(site.resolve(library + "/data"));
    Files.delete(site.resolve(library));

    assertEquals(Optional.empty(), ModelHash.read(site));

    Files.writeString(site.resolve("ae.lock"), "{", StandardCharsets.UTF_8);

    assertEquals(Optional.empty(), ModelHash.read(site));
  }

  // The fingerprint of the canonical form of a design file that is already canonical.
  private static Fingerprint canonical(String text) {
    return Fingerprint.of(text.getBytes(StandardCharsets.UTF_8));
  }

  private static JsonArray pair(String path, Fingerprint print) {
    return new JsonArray(List.of(new JsonString(path), new JsonString(print.text())));
  }
}
