package org.assemblyengine.engine.distribution;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFileAttributeView;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.command.AuthoringLevels;
import org.assemblyengine.engine.command.ComponentSource;
import org.assemblyengine.engine.command.ComponentsAdded;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.FindingCells;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.registry.CarriedLibrary;
import org.assemblyengine.engine.store.FileDurability;
import org.assemblyengine.engine.store.ForcedFileSystem;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins what a run of `ae component add` does to the site beyond what the conformance cases show:
/// that a run which adds nothing leaves `ae.lock` as it was whatever its layout, that a refused run
/// stores no jar, that a library's directory holding something other than a file is refused, and
/// that a lock names only what a power loss leaves.
class ComponentAdderTest {
  private static final Path JARS =
      Path.of(
          System.getProperty("assembly.fixtureRoot"),
          "distribution",
          "base",
          "served",
          "components");
  private static final String BEDROCK =
      "sha256:b0538aa37b6e68717365c117b58fc5cd5403df42b7bbc077ef9f114af51d76c8";
  private static final String LEFT =
      "7d2d8994dafc80483d333127de5a7c33d43d0e130c27ef9b4443200e4de907e0";
  private static final String BEDROCK_DIGEST = BEDROCK.substring("sha256:".length());
  private static final String KIT =
      "ae84357961313b6b0ac3b25fbfc26536b48012f9fb9dffae44679dca13066036";
  // fixture.kit at a version whose library differs, and fixture.twin, which requires it.
  private static final String KIT2 =
      "accb9d68d0cb57886e6ae51d9ec95d297221d66846bdfef2dd7d9fea176d905e";
  private static final String TWIN =
      "b3170b525ccfacd7f98b4dee0bad95f5553dbc42cf2538177a29c6e45e16bf19";
  // fixture.kit at a version that carries no library.
  private static final String KIT_BARE =
      "587297e98a93cdec90a354a2b18dca722a414a8e5a93b86d0ccffd9e903e1fbc";

  // The engine loads no part, so what loads is the caller's word. Here any level does.
  private static final AuthoringLevels ANY_LEVEL = _ -> Optional.empty();

  @TempDir Path site;

  private Outcome<ComponentsAdded> add(String... files) throws IOException {
    return new ComponentAdder(site, Duration.ofSeconds(1))
        .add(new ComponentSource.Files(List.of(files)), ANY_LEVEL);
  }

  private void give(String name, String digest) throws IOException {
    Files.copy(JARS.resolve(digest + ".jar"), site.resolve(name));
  }

  // A lock a person wrote in a layout of their own is the lock of the site until a run changes it.
  @Test
  void aRunThatAddsNothingLeavesALockInAnotherLayoutAsItWas() throws IOException {
    give("bedrock.jar", BEDROCK_DIGEST);
    Files.createDirectories(site.resolve(".ae/components"));
    Files.copy(
        JARS.resolve(BEDROCK_DIGEST + ".jar"),
        site.resolve(".ae/components/" + BEDROCK_DIGEST + ".jar"));
    byte[] lock =
        ("{\"libraries\":{},\"components\":{\"fixture.bedrock\":\"" + BEDROCK + "\"}}")
            .getBytes(StandardCharsets.UTF_8);
    Files.write(site.resolve("ae.lock"), lock);

    var outcome = add("bedrock.jar");

    var done = assertInstanceOf(Outcome.Done.class, outcome);
    assertEquals(
        new ComponentsAdded(
            List.of(new ComponentsAdded.Met.Unchanged("fixture.bedrock")), List.of()),
        done.value());
    assertArrayEquals(lock, Files.readAllBytes(site.resolve("ae.lock")));
  }

  // The registry's own check of the parts of a jar applies to a jar being added: an entry under
  // the directory of the parts that no member of component.json declares is refused with its
  // finding, and `add` has no check of its own.
  @Test
  void aJarWithAnUndeclaredPartIsRefusedWithTheRegistrysFinding() throws IOException {
    var bytes = new ByteArrayOutputStream();
    try (var in = new ZipInputStream(Files.newInputStream(JARS.resolve(BEDROCK_DIGEST + ".jar")));
        var out = new ZipOutputStream(bytes)) {
      for (ZipEntry entry = in.getNextEntry(); entry != null; entry = in.getNextEntry()) {
        out.putNextEntry(new ZipEntry(entry.getName()));
        in.transferTo(out);
        out.closeEntry();
      }
      out.putNextEntry(new ZipEntry("META-INF/assembly/authoring.jar"));
      out.write(1);
      out.closeEntry();
    }
    Files.write(site.resolve("parts.jar"), bytes.toByteArray());

    var refused = assertInstanceOf(Outcome.Refused.class, add("parts.jar"));

    var finding = (Finding) refused.findings().getFirst();
    assertEquals("AE8021", finding.code().text());
    assertEquals(Cause.UNDECLARED_PART, finding.cause());
    assertFalse(Files.exists(site.resolve("ae.lock")));
  }

  // A build tool's default settings write each folder of a jar as a compressed empty entry.
  @Test
  void aJarWithCompressedFolderEntriesIsAdded() throws IOException {
    Files.write(
        site.resolve("plain.jar"),
        rewritten(Files.readAllBytes(jar(BEDROCK_DIGEST)), Map.of("org/", new byte[0])));

    assertInstanceOf(Outcome.Done.class, add("plain.jar"));

    assertTrue(Files.readString(site.resolve("ae.lock")).contains("fixture.bedrock"));
  }

  @Test
  void aJarWithAnEntryThatCannotBeReadIsRefusedByTheEntrysName() throws IOException {
    byte[] jar = rewritten(Files.readAllBytes(jar(BEDROCK_DIGEST)), Map.of("org/", new byte[0]));
    // The name's first place is the local header of the entry, which its data follows.
    String bytes = new String(jar, StandardCharsets.ISO_8859_1);
    jar[bytes.indexOf("org/") + "org/".length()] = (byte) 0xff;
    Files.write(site.resolve("broken.jar"), jar);

    var refused = assertInstanceOf(Outcome.Refused.class, add("broken.jar"));

    var finding = (Finding) refused.findings().getFirst();
    assertEquals(Cause.NOT_A_COMPONENT, finding.cause());
    assertEquals(
        "The component broken.jar cannot be added. The entry org/ of the jar cannot be read.",
        finding.message());
    assertFalse(Files.exists(site.resolve("ae.lock")));
  }

  // No fixture can hold a symbolic link. The lock names the library in the first run that is
  // refused and nothing of the component in the second.
  @Test
  void aLibraryDirectoryWithALinkInItIsRefusedWhetherOrNotTheLockNamesIt() throws IOException {
    give("kit.jar", KIT);
    assertInstanceOf(Outcome.Done.class, add("kit.jar"));
    Path library = site.resolve(".ae/libraries/" + kitLibrary().fingerprint().digits());
    Files.createSymbolicLink(library.resolve("linked.ae"), library.resolve("posts.ae"));

    assertRefused(Cause.NOT_A_FILE, add("kit.jar"));

    Files.delete(site.resolve("ae.lock"));
    assertRefused(Cause.NOT_A_FILE, add("kit.jar"));
    assertFalse(Files.exists(site.resolve("ae.lock")));
    assertTrue(Files.isSymbolicLink(library.resolve("linked.ae")));
  }

  // Each pass cuts the power one force later than the one before, until a run gets through.
  @Test
  void aPowerLossNeverLeavesALockThatNamesWhatTheDiskDidNotKeep() throws IOException {
    CarriedLibrary library = kitLibrary();
    String directory = ".ae/libraries/" + library.fingerprint().digits();
    int cut = 0;
    for (boolean finished = false; !finished; cut++) {
      Path run = Files.createDirectory(site.resolve("run" + cut));
      Files.copy(JARS.resolve(KIT + ".jar"), run.resolve("kit.jar"));
      var disk = new ForcedFileSystem(run);
      int boundary = cut;
      var forces = new AtomicInteger();
      disk.cutBefore(path -> forces.getAndIncrement() == boundary);
      try {
        new ComponentAdder(run, Duration.ofSeconds(1), disk)
            .add(new ComponentSource.Files(List.of("kit.jar")), ANY_LEVEL);
        finished = true;
      } catch (ForcedFileSystem.PowerCut stopped) {
        assertEquals(boundary + 1, forces.get(), stopped.getMessage());
      }

      Path kept = disk.recoverInto(site.resolve("kept" + cut));
      boolean locked = Files.exists(kept.resolve("ae.lock"));
      assertTrue(locked || !finished, "a run that finished kept no lock");
      if (locked) {
        assertArrayEquals(
            Files.readAllBytes(JARS.resolve(KIT + ".jar")),
            Files.readAllBytes(kept.resolve(".ae/components/" + KIT + ".jar")));
      }
      if (locked || Files.exists(kept.resolve(directory))) {
        assertHolds(library.files(), kept.resolve(directory), "cut before force " + boundary);
      }
    }
    // The jar, the library's files and directories, both directories of the site and the lock.
    assertTrue(cut > 10, "forces cut: " + cut);
  }

  private Outcome<ComponentsAdded> replace(String file) throws IOException {
    return new ComponentAdder(site, Duration.ofSeconds(1))
        .add(new ComponentSource.Files(List.of(file), true), ANY_LEVEL);
  }

  // A site with fixture.kit added, and the jar of its other version beside it.
  private Path addedKit() throws IOException {
    give("kit.jar", KIT);
    give("other.jar", KIT2);
    assertInstanceOf(Outcome.Done.class, add("kit.jar"));
    return site.resolve(".ae/libraries/" + kitLibrary().fingerprint().digits());
  }

  @Test
  void aReplacementNamesTheLibraryItReplacedAndLeavesItsDirectory() throws IOException {
    Path old = addedKit();
    CarriedLibrary library = CarriedLibrary.of(Files.readAllBytes(jar(KIT2))).orElseThrow();

    var done = assertInstanceOf(Outcome.Done.class, replace("other.jar"));

    assertEquals(
        new ComponentsAdded(
            List.of(
                new ComponentsAdded.Met.Replaced(
                    "fixture.kit",
                    new ComponentsAdded.LockedJar(Optional.empty(), "sha256:" + KIT),
                    new ComponentsAdded.LockedJar(Optional.empty(), "sha256:" + KIT2))),
            List.of(
                new ComponentsAdded.LibraryChange(
                    "fixture.kit",
                    kitLibrary().fingerprint().text(),
                    Optional.of(library.fingerprint().text())))),
        done.value());
    assertHolds(kitLibrary().files(), old, "the old library");
  }

  @Test
  void replacementPreservesAnEditedLibraryAndItsLock() throws IOException {
    Path edited = addedKit().resolve("posts.ae");
    byte[] before = Files.readAllBytes(site.resolve("ae.lock"));
    Files.writeString(edited, "authored");

    assertRefused(Cause.FINGERPRINT_MISMATCH, replace("other.jar"));

    assertArrayEquals(before, Files.readAllBytes(site.resolve("ae.lock")));
    assertEquals("authored", Files.readString(edited));
    assertFalse(Files.exists(site.resolve(".ae/components/" + KIT2 + ".jar")));
  }

  @Test
  void aLibraryEditedWhileTheRunStoresStaysLocked() throws IOException {
    give("bare.jar", KIT_BARE);
    Path edited = addedKit().resolve("posts.ae");
    byte[] before = Files.readAllBytes(site.resolve("ae.lock"));
    FileDurability editing =
        (path, channel) -> {
          Files.writeString(edited, "authored");
          FileDurability.SYSTEM.force(path, channel);
        };

    for (String file : List.of("other.jar", "bare.jar")) {
      Files.write(edited, kitLibrary().files().get("posts.ae"));

      var outcome =
          new ComponentAdder(site, Duration.ofSeconds(1), editing)
              .add(new ComponentSource.Files(List.of(file), true), ANY_LEVEL);

      assertRefused(Cause.FINGERPRINT_MISMATCH, outcome);
      assertArrayEquals(before, Files.readAllBytes(site.resolve("ae.lock")), file);
      assertEquals("authored", Files.readString(edited), file);
    }
  }

  @Test
  void aLibraryPlaceThatCannotBeLookedAtIsNotAnAbsentDirectory() throws IOException {
    give("bare.jar", KIT_BARE);
    Path library = addedKit();
    Path libraries = library.getParent();
    byte[] before = Files.readAllBytes(site.resolve("ae.lock"));
    assumeTrue(Files.getFileAttributeView(libraries, PosixFileAttributeView.class) != null);
    var permissions = Files.getPosixFilePermissions(libraries);
    Files.setPosixFilePermissions(libraries, Set.of());

    try {
      // A user that can read it anyway, such as root, cannot show the failure.
      assumeFalse(Files.isReadable(libraries));
      for (String file : List.of("other.jar", "bare.jar")) {
        var failed = assertThrows(EngineIoException.class, () -> replace(file), file);
        assertEquals(site.relativize(library).toString(), failed.path(), file);
      }
    } finally {
      Files.setPosixFilePermissions(libraries, permissions);
    }

    assertArrayEquals(before, Files.readAllBytes(site.resolve("ae.lock")));
  }

  // No fixture can hold a symbolic link.
  @Test
  void replacementKeepsALibraryThatSomethingWasLinkedInto() throws IOException {
    Path library = addedKit();
    byte[] before = Files.readAllBytes(site.resolve("ae.lock"));
    Files.createSymbolicLink(library.resolve("linked.ae"), library.resolve("posts.ae"));

    assertRefused(Cause.NOT_A_FILE, replace("other.jar"));

    assertArrayEquals(before, Files.readAllBytes(site.resolve("ae.lock")));
    assertFalse(Files.exists(site.resolve(".ae/components/" + KIT2 + ".jar")));
  }

  @Test
  void aLinkToNothingAtTheLibrarysPlaceIsNotAnAbsentDirectory() throws IOException {
    give("bare.jar", KIT_BARE);
    Path library = addedKit();
    byte[] before = Files.readAllBytes(site.resolve("ae.lock"));
    Files.move(library, site.resolve("moved"));
    Files.createSymbolicLink(library, site.resolve("nowhere"));

    for (String file : List.of("other.jar", "bare.jar")) {
      var refused = assertInstanceOf(Outcome.Refused.class, replace(file));
      assertEquals(1, refused.findings().size(), file);
      assertRefused(Cause.MISSING, replace(file));
      var finding = (Finding) refused.findings().getFirst();
      assertTrue(
          finding.message().contains("Something that is not a directory is at"), finding.message());
    }

    assertArrayEquals(before, Files.readAllBytes(site.resolve("ae.lock")));
    assertTrue(Files.isSymbolicLink(library));
    assertFalse(Files.exists(site.resolve(".ae/components/" + KIT2 + ".jar")));
  }

  @Test
  void aLibraryBehindALinkToItsDirectoryIsReplaced() throws IOException {
    Path library = addedKit();
    Path moved = Files.move(library, site.resolve("moved"));
    Files.createSymbolicLink(library, moved);

    assertInstanceOf(Outcome.Done.class, replace("other.jar"));

    assertHolds(kitLibrary().files(), moved, "the old library");
  }

  @Test
  void aHeldJarWithOtherBytesDoesNotShowWhereTheLibraryCameFrom() throws IOException {
    addedKit();
    byte[] before = Files.readAllBytes(site.resolve("ae.lock"));
    Files.copy(
        jar(KIT2),
        site.resolve(".ae/components/" + KIT + ".jar"),
        StandardCopyOption.REPLACE_EXISTING);

    assertLibraryLocked("does not hold the locked jar of fixture.kit", replace("other.jar"));

    assertArrayEquals(before, Files.readAllBytes(site.resolve("ae.lock")));
  }

  @Test
  void aLibraryLockedWithNoComponentIsNotReplaced() throws IOException {
    give("other.jar", KIT2);
    Fingerprint library = kitLibrary().fingerprint();
    Files.writeString(
        site.resolve("ae.lock"),
        "{\"components\":{},\"libraries\":{\"fixture.kit\":\"" + library.text() + "\"}}");

    assertLibraryLocked("but no component fixture.kit", replace("other.jar"));

    assertFalse(Files.exists(site.resolve(".ae/components")));
  }

  private static void assertLibraryLocked(String reason, Outcome<ComponentsAdded> outcome) {
    var refused = assertInstanceOf(Outcome.Refused.class, outcome);
    var finding = (Finding) refused.findings().getFirst();
    assertEquals(Code.DISTRIBUTION_COMPONENT, finding.code());
    assertEquals(Cause.LIBRARY_LOCKED, finding.cause());
    assertTrue(finding.message().contains(reason), finding.message());
  }

  private static CarriedLibrary kitLibrary() throws IOException {
    return CarriedLibrary.of(Files.readAllBytes(JARS.resolve(KIT + ".jar"))).orElseThrow();
  }

  private static void assertHolds(Map<String, byte[]> files, Path directory, String when)
      throws IOException {
    for (Map.Entry<String, byte[]> file : files.entrySet()) {
      Path held = directory.resolve(file.getKey());
      assertTrue(Files.isRegularFile(held), when + ": " + file.getKey() + " is missing");
      assertArrayEquals(file.getValue(), Files.readAllBytes(held), when + ": " + file.getKey());
    }
    try (Stream<Path> walk = Files.walk(directory)) {
      assertEquals(files.size(), walk.filter(Files::isRegularFile).count(), when);
    }
  }

  // The finding of the library, which is the first a run gives here.
  private static void assertRefused(Cause cause, Outcome<ComponentsAdded> outcome) {
    var refused = assertInstanceOf(Outcome.Refused.class, outcome);
    var finding = (Finding) refused.findings().getFirst();
    assertEquals("AE8007", finding.code().text());
    assertEquals(cause, finding.cause());
  }

  // The second jar requires a component the lock lacks, so the new lock would not load, and the
  // first, whose jar and library are sound, is not stored either.
  @Test
  void aRefusedRunStoresNoJarAndWritesNoLock() throws IOException {
    give("kit.jar", KIT);
    give("left.jar", LEFT);

    var outcome = add("kit.jar", "left.jar");

    assertInstanceOf(Outcome.Refused.class, outcome);
    assertFalse(Files.exists(site.resolve("ae.lock")));
    assertFalse(Files.exists(site.resolve(".ae/libraries")));
    try (Stream<Path> walk = Files.walk(site)) {
      assertEquals(
          List.of(site.resolve("kit.jar"), site.resolve("left.jar")),
          walk.filter(path -> path.getFileName().toString().endsWith(".jar")).sorted().toList());
    }
  }

  // What is stored is told apart by the name below its scratch name and by its bytes, so the order
  // of the jars, of the libraries, of their files and of the lock is one list.
  @Test
  void jarsAreWrittenBeforeLibrariesInTheOrderTheirComponentsWereMet() throws IOException {
    give("twin.jar", TWIN);
    give("kit.jar", KIT2);
    var written = new ArrayList<Written>();

    var outcome =
        new ComponentAdder(site, Duration.ofSeconds(1), recording(written))
            .add(new ComponentSource.Files(List.of("twin.jar", "kit.jar")), ANY_LEVEL);

    assertInstanceOf(Outcome.Done.class, outcome);
    var expected = new ArrayList<Written>();
    for (String jar : List.of(TWIN, KIT2)) {
      expected.add(new Written("jar", Fingerprint.of(Files.readAllBytes(jar(jar)))));
    }
    for (String jar : List.of(TWIN, KIT2)) {
      CarriedLibrary.of(Files.readAllBytes(jar(jar)))
          .orElseThrow()
          .files()
          .forEach((path, bytes) -> expected.add(new Written(path, Fingerprint.of(bytes))));
    }
    expected.add(
        new Written("ae.lock", Fingerprint.of(Files.readAllBytes(site.resolve("ae.lock")))));
    assertEquals(expected, written);
  }

  /// One write: the kind or name of the file and the fingerprint of the bytes written to it.
  private record Written(String what, Fingerprint bytes) {}

  private FileDurability recording(List<Written> written) {
    return new FileDurability() {
      @Override
      public void force(Path path, FileChannel channel) throws IOException {
        FileDurability.SYSTEM.force(path, channel);
      }

      @Override
      public void write(Path path, byte[] bytes, StandardOpenOption... options) throws IOException {
        written.add(new Written(what(site.relativize(path)), Fingerprint.of(bytes)));
        FileDurability.SYSTEM.write(path, bytes, options);
      }
    };
  }

  // A jar is written in `.ae/components/` and the lock in `.ae/`, each under a scratch name, and a
  // library's file below the scratch name of its directory.
  private static String what(Path written) {
    if (written.startsWith(".ae/components")) {
      return "jar";
    }
    if (written.startsWith(".ae/libraries")) {
      return written.subpath(3, written.getNameCount()).toString();
    }
    return "ae.lock";
  }

  // No fixture can hold a symbolic link. Neither one is a directory, so nothing can be stored over
  // it, and the run must say so before it stores the jar.
  @Test
  void aLinkToNoDirectoryInTheLibrarysPlaceIsRefusedAndNothingIsStored() throws IOException {
    give("kit.jar", KIT);
    Path place = site.resolve(".ae/libraries/" + kitLibrary().fingerprint().digits());
    Files.createDirectories(place.getParent());

    for (Path target : List.of(site.resolve("nowhere"), site.resolve("kit.jar"))) {
      Files.createSymbolicLink(place, target);

      assertRefused(Cause.MISSING, add("kit.jar"));

      assertFalse(Files.exists(site.resolve(".ae/components")));
      assertFalse(Files.exists(site.resolve("ae.lock")));
      assertEquals(target, Files.readSymbolicLink(place));
      Files.delete(place);
    }
  }

  // The site gives the finding of the requirement before the run and after it, and it says nothing
  // of the jar's bytes, so the library the site lacks is still stored.
  @Test
  void aMissingRequirementTheSiteAlreadyLacksDoesNotKeepALibraryFromIt() throws IOException {
    byte[] jar =
        rewritten(
            Files.readAllBytes(jar(KIT)),
            Map.of(
                "component.json",
                ("{\"id\": \"fixture.kit\", \"api\": \"0.5.24\", \"requires\": [\"fixture.ghost\"],"
                        + " \"exports\": [], \"entry\": \"fixture.kit.Entry\"}")
                    .getBytes(StandardCharsets.UTF_8)));
    Fingerprint fingerprint = Fingerprint.of(jar);
    Files.write(site.resolve("kit.jar"), jar);
    Files.createDirectories(site.resolve(".ae/components"));
    Files.write(site.resolve(".ae/components/" + fingerprint.digits() + ".jar"), jar);
    Files.writeString(
        site.resolve("ae.lock"),
        "{\"components\":{\"fixture.kit\":\"" + fingerprint.text() + "\"},\"libraries\":{}}");

    assertInstanceOf(Outcome.Done.class, add("kit.jar"));

    String library = CarriedLibrary.of(jar).orElseThrow().fingerprint().digits();
    assertTrue(Files.isDirectory(site.resolve(".ae/libraries/" + library)));
  }

  // The site's finding names both missing components before the run and one after it. Refusing it
  // as a new finding would leave no way to add the two one at a time.
  @Test
  void oneOfTwoMissingRequirementsCanBeAddedAlone() throws IOException {
    byte[] jar =
        rewritten(
            Files.readAllBytes(jar(KIT)),
            Map.of(
                "component.json",
                ("{\"id\": \"fixture.kit\", \"api\": \"0.5.24\","
                        + " \"requires\": [\"fixture.bedrock\", \"fixture.ghost\"],"
                        + " \"exports\": [], \"entry\": \"fixture.kit.Entry\"}")
                    .getBytes(StandardCharsets.UTF_8)));
    lockedWithNoLibrary(jar);
    give("bedrock.jar", BEDROCK_DIGEST);

    assertInstanceOf(Outcome.Done.class, add("bedrock.jar"));

    assertTrue(Files.readString(site.resolve("ae.lock")).contains("fixture.bedrock"));
  }

  // A part the worker cannot load keeps every part of the site from loading, so its jar is not
  // stored. A jar the site already locks is the site's to keep.
  @Test
  void aJarWhosePartCannotBeLoadedIsRefusedUnlessTheSiteAlreadyLocksIt() throws IOException {
    byte[] jar = withPart("fixture.kit", "0.3.0");
    Files.write(site.resolve("kit.jar"), jar);
    var source = new ComponentSource.Files(List.of("kit.jar"));
    var adder = new ComponentAdder(site, Duration.ofSeconds(1));

    var refused = adder.add(source, level -> Optional.of("It needs " + level + "."));

    String stored = ".ae/components/" + Fingerprint.of(jar).digits() + ".jar";
    assertEquals(
        new Outcome.Refused<>(
            List.of(
                new Finding.Named(
                    Code.AUTHORING_PART,
                    Cause.UNSUPPORTED_API,
                    new Place.WholeFile(stored),
                    "fixture.kit",
                    FindingCells.NONE,
                    "It needs 0.3.0."))),
        refused);
    assertFalse(Files.exists(site.resolve(".ae/components")));
    assertFalse(Files.exists(site.resolve("ae.lock")));

    assertInstanceOf(Outcome.Done.class, adder.add(source, ANY_LEVEL));
    assertInstanceOf(Outcome.Done.class, adder.add(source, _ -> Optional.of("No level.")));
  }

  // The refusal is for a jar that changes the lock, so one the lock already names is stored again
  // when its file has gone missing.
  @Test
  void aLockedJarWhoseFileIsGoneIsPutBackWhateverItsPartNeeds() throws IOException {
    byte[] jar = withPart("fixture.kit", "0.3.0");
    Files.write(site.resolve("kit.jar"), jar);
    var source = new ComponentSource.Files(List.of("kit.jar"));
    var adder = new ComponentAdder(site, Duration.ofSeconds(1));
    assertInstanceOf(Outcome.Done.class, adder.add(source, ANY_LEVEL));
    Path stored = site.resolve(".ae/components/" + Fingerprint.of(jar).digits() + ".jar");
    Files.delete(stored);

    assertInstanceOf(Outcome.Done.class, adder.add(source, _ -> Optional.of("No level.")));

    assertArrayEquals(jar, Files.readAllBytes(stored));
  }

  // The kit that carries no library, under this id with an authoring part of this level, which is
  // empty.
  private static byte[] withPart(String id, String level) throws IOException {
    String descriptor =
        "{\"id\": \""
            + id
            + "\", \"api\": \"0.5.24\", \"requires\": [], \"exports\": [], \"entry\":"
            + " \"fixture.kit.Entry\", \"authoring\": {\"api\": \""
            + level
            + "\", \"entry\": \"fixture.kit.authoring.Entry\", \"exports\": []}}";
    return rewritten(
        Files.readAllBytes(jar(KIT_BARE)),
        Map.of(
            "component.json",
            descriptor.getBytes(StandardCharsets.UTF_8),
            "META-INF/assembly/authoring.jar",
            new byte[0]));
  }

  private static Path jar(String digest) {
    return JARS.resolve(digest + ".jar");
  }

  // The jar with each of these entries given other bytes, and those it lacks added.
  private static byte[] rewritten(byte[] jar, Map<String, byte[]> replaced) throws IOException {
    var added = new TreeMap<>(replaced);
    var bytes = new ByteArrayOutputStream();
    try (var in = new ZipInputStream(new ByteArrayInputStream(jar));
        var out = new ZipOutputStream(bytes)) {
      for (ZipEntry entry = in.getNextEntry(); entry != null; entry = in.getNextEntry()) {
        byte[] held = in.readAllBytes();
        out.putNextEntry(new ZipEntry(entry.getName()));
        out.write(replaced.getOrDefault(entry.getName(), held));
        out.closeEntry();
        added.remove(entry.getName());
      }
      for (Map.Entry<String, byte[]> entry : added.entrySet()) {
        out.putNextEntry(new ZipEntry(entry.getKey()));
        out.write(entry.getValue());
        out.closeEntry();
      }
    }
    return bytes.toByteArray();
  }

  // A lock that names the component with this jar and no library, as an engine that stored none
  // left it, in a site that holds the jar.
  private void lockedWithNoLibrary(byte[] jar) throws IOException {
    Fingerprint fingerprint = Fingerprint.of(jar);
    Files.write(site.resolve("kit.jar"), jar);
    Files.createDirectories(site.resolve(".ae/components"));
    Files.write(site.resolve(".ae/components/" + fingerprint.digits() + ".jar"), jar);
    Files.writeString(
        site.resolve("ae.lock"),
        "{\"components\":{\"fixture.kit\":\"" + fingerprint.text() + "\"},\"libraries\":{}}");
  }

  // A family's finding names its block, so only its place says which component it is of.
  @Test
  void aBrokenFamilyRuleTheSiteAlreadyHasKeepsTheLibraryFromItsComponent() throws IOException {
    String families =
        "{\"minecraft:oak_fence\": {\"mask\": {\"properties\": [], \"fields\": [],"
            + " \"transition\": []}, \"connections\": {\"north\": {\"direction\": \"north\","
            + " \"connected\": \"true\", \"unconnected\": \"false\","
            + " \"neighbors\": [{\"sturdy\": \"south\"}]}}}}";
    lockedWithNoLibrary(
        rewritten(
            Files.readAllBytes(jar(KIT)),
            Map.of("families.json", families.getBytes(StandardCharsets.UTF_8))));
    byte[] lock = Files.readAllBytes(site.resolve("ae.lock"));

    var refused = assertInstanceOf(Outcome.Refused.class, add("kit.jar"));

    var finding = (Finding) refused.findings().getFirst();
    assertEquals("AE8011", finding.code().text());
    assertEquals(Cause.UNMASKED_CONNECTION, finding.cause());
    assertArrayEquals(lock, Files.readAllBytes(site.resolve("ae.lock")));
    assertFalse(Files.exists(site.resolve(".ae/libraries")));
  }

  // The component is locked and its jar held, so a run that took the jar for one with no library
  // would answer that it is unchanged while a load refuses it.
  @Test
  void aJarWhoseLibraryEntriesAllBreakThePathRuleIsNotUnchanged() throws IOException {
    var bytes = new ByteArrayOutputStream();
    try (var in = new ZipInputStream(Files.newInputStream(jar(BEDROCK_DIGEST)));
        var out = new ZipOutputStream(bytes)) {
      for (ZipEntry entry = in.getNextEntry(); entry != null; entry = in.getNextEntry()) {
        out.putNextEntry(new ZipEntry(entry.getName()));
        in.transferTo(out);
        out.closeEntry();
      }
      out.putNextEntry(new ZipEntry("META-INF/assembly/library/Posts.ae"));
      out.write(1);
      out.closeEntry();
    }
    byte[] jar = bytes.toByteArray();
    Fingerprint fingerprint = Fingerprint.of(jar);
    Files.write(site.resolve("bedrock.jar"), jar);
    Files.createDirectories(site.resolve(".ae/components"));
    Files.write(site.resolve(".ae/components/" + fingerprint.digits() + ".jar"), jar);
    Files.writeString(
        site.resolve("ae.lock"),
        "{\"components\":{\"fixture.bedrock\":\"" + fingerprint.text() + "\"},\"libraries\":{}}");

    var refused = assertInstanceOf(Outcome.Refused.class, add("bedrock.jar"));

    List<?> findings = refused.findings();
    assertTrue(
        findings.stream().anyMatch(finding -> ((Finding) finding).cause() == Cause.UNDECLARED_PART),
        findings.toString());
  }

  // The causes of each code a read of a site gives, on the side of a finding that refuses a run
  // although the site gives it already. A new cause is on neither until someone puts it on one.
  private static final Map<Code, Set<Cause>> OF_WHAT_IS_HELD =
      Map.of(
          Code.LOCK_COMPONENT,
          EnumSet.of(
              Cause.CLASS_PATH,
              Cause.CONSUMER_TOO_OLD,
              Cause.CRC_MISMATCH,
              Cause.DUPLICATE_CLASS,
              Cause.DUPLICATE_ENTRY,
              Cause.ENTRIES_TOO_LARGE,
              Cause.FINGERPRINT_MISMATCH,
              Cause.INVALID_ENTRY,
              Cause.INVALID_MANIFEST,
              Cause.INVALID_MEMBERS,
              Cause.INVALID_PROVIDER_FLOOR,
              Cause.NAME_MISMATCH,
              Cause.NO_COMPONENT_FILE,
              Cause.NOT_A_CLASS,
              Cause.NOT_A_VALUE,
              Cause.NOT_A_ZIP,
              Cause.PROVIDER_TOO_OLD,
              Cause.RUN_DEPENDENT,
              Cause.SHADOWS_API,
              Cause.UNKNOWN_ENTRY,
              Cause.UNKNOWN_EXPORT,
              Cause.UNLISTED_CLASS,
              Cause.UNLISTED_MEMBER,
              Cause.UNLISTED_SUPERTYPE,
              Cause.UNSUPPORTED_API,
              Cause.UNVERIFIABLE_RELEASE,
              Cause.VERSIONED_CLASSES,
              Cause.WRONG_ID),
          Code.LOCK_PART,
          EnumSet.of(Cause.MISSING_PART, Cause.UNDECLARED_PART),
          Code.LOCK_LIBRARY,
          EnumSet.of(
              Cause.FINGERPRINT_MISMATCH,
              Cause.INVALID_MEMBERS,
              Cause.MISSING,
              Cause.NO_LIBRARY_FILE,
              Cause.NOT_A_FILE,
              Cause.NOT_A_VALUE,
              Cause.NOT_LOCKED),
          Code.BLOCK_PACK_FILE,
          EnumSet.of(Cause.INVALID_MEMBERS, Cause.NOT_A_VALUE),
          Code.BLOCK_PACK_FAMILY,
          EnumSet.of(
              Cause.EMPTY_DESIGN_SET,
              Cause.EMPTY_MERGE,
              Cause.MASKED_DESIGN_SET,
              Cause.MASKED_MERGE,
              Cause.OVERLAPPING_DESIGN_SET,
              Cause.PREDICTED_CORNER,
              Cause.PREDICTED_POST,
              Cause.REPEATED_MERGE,
              Cause.UNLINED_POST,
              Cause.UNMASKED_CONNECTION,
              Cause.UNSAMPLED_DESIGN_SET));
  private static final Map<Code, Set<Cause>> OF_THE_SITE =
      Map.of(
          Code.LOCK_COMPONENT,
          EnumSet.of(
              Cause.MISSING,
              Cause.RESERVED_SEGMENT,
              Cause.SHADOWS_COMPONENT,
              Cause.SHARED_SEGMENT,
              Cause.UNKNOWN_REQUIREMENT),
          Code.BLOCK_PACK_FAMILY,
          EnumSet.of(Cause.ASYMMETRIC_TRANSITION, Cause.SHARED_FAMILY));

  @Test
  void everyCauseOfAReadIsOnOneSideOfWhetherItRefusesARunAnyway() {
    var jar = new Place.WholeFile(".ae/components/" + KIT + ".jar");
    var other = new Place.WholeFile(".ae/components/" + LEFT + ".jar");

    OF_WHAT_IS_HELD.forEach((code, held) -> {
      Set<Cause> site = OF_THE_SITE.getOrDefault(code, Set.of());
      var listed = EnumSet.copyOf(held);
      listed.addAll(site);
      assertEquals(Set.copyOf(code.causes()), listed, code.text());
      assertEquals(code.causes().size(), held.size() + site.size(), code.text());

      for (Cause cause : code.causes()) {
        String what = code.text() + " " + cause.text();
        boolean refuses = held.contains(cause);
        assertEquals(refuses, refuses(code, cause, other, "fixture.kit", jar), what + " by name");
        assertEquals(refuses, refuses(code, cause, jar, "minecraft:chest", jar), what + " by jar");
        assertFalse(refuses(code, cause, other, "fixture.left", jar), what + " of another");
      }
    });
  }

  // Whether a finding refuses the run of a component `fixture.kit` whose jar is at `carried`.
  private static boolean refuses(Code code, Cause cause, Place at, String name, Place carried) {
    return ComponentAdder.refusesAnyway(
        new Finding.Named(code, cause, at, name), Set.of("fixture.kit"), Set.of(carried));
  }
}
