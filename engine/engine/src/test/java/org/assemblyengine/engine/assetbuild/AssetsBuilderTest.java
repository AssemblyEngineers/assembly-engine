package org.assemblyengine.engine.assetbuild;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.command.AssetsBuilt;
import org.assemblyengine.engine.command.AssetsRequest;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/// Pins what the conformance cases cannot show, since a folder of files cannot hold them: a zip
/// file with an entry whose data cannot be inflated, and what that does to the source that holds
/// it, whether the entry is past the bound on one entry or not; that the archive is a zip file
/// whose entries and checksums are intact; that no scratch file outlives a run, however it ends;
/// and that the code that builds the archive opens no connection and runs no code of its inputs.
class AssetsBuilderTest {
  private static final String TEXTURES = "assets/minecraft/textures/block/";
  private static final String BIG = TEXTURES + "big.png";
  private static final String RUNTIME = "java/lang/Runtime";
  private static final String PACKAGE = "org/assemblyengine/engine/assetbuild";
  // A megabyte past the bound on one entry, so that the bytes damaged at the end of the data come
  // after the bound is passed and not before.
  private static final long PAST_THE_BOUND = 67_108_864 + (1 << 20);

  @TempDir Path site;
  @TempDir Path scratch;

  private void write(String path, byte[] bytes) throws IOException {
    Files.createDirectories(site.resolve(path).getParent());
    Files.write(site.resolve(path), bytes);
  }

  private static byte[] text(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }

  private void client() throws IOException {
    var entries = new LinkedHashMap<String, byte[]>();
    entries.put("version.json", Jars.version("1.20.1"));
    entries.put(TEXTURES + "stone.png", text("client stone"));
    write("client.jar", Jars.zip(entries));
  }

  private static AssetsRequest request(List<String> packs) {
    return new AssetsRequest("1.20.1", "client.jar", Optional.empty(), packs, "out.zip");
  }

  private Outcome<AssetsBuilt> build(AssetsRequest request) throws EngineIoException {
    return new AssetsBuilder(site, scratch).build(request, (done, total) -> {});
  }

  // The cause and name of each finding of a refusal, in order.
  private static List<String> refusal(Outcome<AssetsBuilt> outcome) {
    Outcome.Refused<?> refused = assertInstanceOf(Outcome.Refused.class, outcome);
    var found = new ArrayList<String>();
    for (Finding finding : refused.findings()) {
      Finding.Named named = assertInstanceOf(Finding.Named.class, finding);
      found.add(named.cause().text() + " " + named.name());
    }
    return found;
  }

  private static AssetsBuilt built(Outcome<AssetsBuilt> outcome) {
    Outcome.Done<?> done = assertInstanceOf(Outcome.Done.class, outcome);
    return assertInstanceOf(AssetsBuilt.class, done.value());
  }

  @Test
  void aSourceWithAnEntryThatCannotBeInflatedIsNotAZipFile() throws IOException {
    client();
    var entries = new LinkedHashMap<String, byte[]>();
    entries.put(TEXTURES + "a.png", text("a"));
    entries.put(TEXTURES + "b.png", text("b"));
    write("pack.zip", Jars.damaged(Jars.zip(entries), TEXTURES + "b.png"));

    assertEquals(List.of("not_a_zip pack.zip"), refusal(build(request(List.of("pack.zip")))));
  }

  @Test
  void anEntryPastTheBoundThatIsKeptIsRefusedForItsSizeWhateverTheRestOfItsData()
      throws IOException {
    client();
    write("pack.zip", Jars.zerosDamagedAtTheEnd(BIG, PAST_THE_BOUND));

    assertEquals(
        List.of("entry_too_large pack.zip!/" + BIG), refusal(build(request(List.of("pack.zip")))));
  }

  @Test
  void anEntryPastTheBoundThatAHigherSourceReplacesIsReadToItsEnd() throws IOException {
    client();
    write("low.zip", Jars.zerosDamagedAtTheEnd(BIG, PAST_THE_BOUND));
    write("high.zip", Jars.zip(Map.of(BIG, text("small"))));

    assertEquals(
        List.of("not_a_zip low.zip"), refusal(build(request(List.of("low.zip", "high.zip")))));
  }

  @Test
  void anEntryPastTheBoundThatCanBeInflatedAndIsReplacedIsNoFinding() throws IOException {
    client();
    write("low.zip", Jars.zeros(BIG, PAST_THE_BOUND));
    write("high.zip", Jars.zip(Map.of(BIG, text("small"))));

    AssetsBuilt archive = built(build(request(List.of("low.zip", "high.zip"))));

    assertEquals(3, archive.entries());
  }

  @Test
  void aJarRefusedAfterTheMergeTakesTheFindingsOfTheJarsNestedInItWithIt() throws IOException {
    client();
    String own = TEXTURES + "m.png";
    String inner = TEXTURES + "n.png";
    byte[] nested = Jars.zerosDamagedAtTheEnd(inner, PAST_THE_BOUND);
    var replacing = new LinkedHashMap<String, byte[]>();
    replacing.put(own, text("own"));
    replacing.put(inner, text("inner"));
    write("pack.zip", Jars.zip(replacing));
    var request =
        new AssetsRequest(
            "1.20.1", "client.jar", Optional.of("mods"), List.of("pack.zip"), "out.zip");

    // Control: only the nested jar has an entry past the bound that cannot be inflated, and a
    // higher source replaces it, so the nested jar is the one that is not a zip file.
    write("mods/m.jar", Jars.zip(Map.of("META-INF/jars/n.jar", nested)));
    assertEquals(List.of("not_a_zip mods/m.jar!/META-INF/jars/n.jar"), refusal(build(request)));

    // Now the jar that holds it has such an entry too. It is refused alone: the jar nested in it
    // was read as if it were not.
    byte[] both =
        Jars.zerosDamagedAtTheEnd(Map.of("META-INF/jars/n.jar", nested), own, PAST_THE_BOUND);
    write("mods/m.jar", both);
    assertEquals(List.of("not_a_zip mods/m.jar"), refusal(build(request)));
  }

  @Test
  void aJarRefusedWhileReadAndAgainAfterTheMergeIsRefusedOnce() throws IOException {
    client();
    // A mod holds a texture whose data breaks off after 70 MiB, which a pack replaces, and a nested
    // jar whose data breaks off at once. Either makes it not a zip file, and it has one finding.
    write(
        "mods/m.jar",
        RawZip.write(
            List.of(
                RawZip.broken(TEXTURES + "x.png", 70L << 20),
                RawZip.broken("META-INF/jars/n.jar", 10))));
    write("pack.zip", Jars.zip(Map.of(TEXTURES + "x.png", text("pack x"))));
    var request =
        new AssetsRequest(
            "1.20.1", "client.jar", Optional.of("mods"), List.of("pack.zip"), "o.zip");

    assertEquals(List.of("not_a_zip mods/m.jar"), refusal(build(request)));
  }

  @Test
  void aModRefusedAfterTheMergeReplacesNothingOfTheClient() throws IOException {
    RawZip.Entry stone = RawZip.stored(TEXTURES + "stone.png", text("client stone"));
    RawZip.Entry version = RawZip.stored("version.json", Jars.version("1.20.1"));
    // The client holds a texture whose data breaks off after 70 MiB. A mod refused for a nested jar
    // that cannot be inflated, or for a name twice, gives no entry, so the client keeps its texture
    // and is no reason to refuse the run: the mod has the only finding either way.
    write(
        "client.jar",
        RawZip.write(List.of(version, stone, RawZip.broken(TEXTURES + "x.png", 70L << 20))));
    RawZip.Entry small = RawZip.stored(TEXTURES + "x.png", text("mod x"));
    var request =
        new AssetsRequest("1.20.1", "client.jar", Optional.of("mods"), List.of(), "out.zip");

    write("mods/m.jar", RawZip.write(List.of(small, RawZip.broken("META-INF/jars/n.jar", 10))));
    assertEquals(List.of("not_a_zip mods/m.jar"), refusal(build(request)));

    RawZip.Entry model = RawZip.stored("assets/minecraft/models/block/d.json", text("{}"));
    write("mods/m.jar", RawZip.write(List.of(small, model, model)));
    assertEquals(List.of("duplicate_entry mods/m.jar"), refusal(build(request)));

    // A mod that can be used does replace the client's texture, and the client is not a zip file.
    write("mods/m.jar", RawZip.write(List.of(small)));
    assertEquals(List.of("not_a_zip client.jar"), refusal(build(request)));
  }

  @Test
  void aSourceRefusedAfterTheMergeNoLongerReplacesWhatItsNestedJarsReplaced() throws IOException {
    RawZip.Entry version = RawZip.stored("version.json", Jars.version("1.20.1"));
    // The client holds a texture whose data breaks off after 70 MiB. A jar nested in a mod replaces
    // it, and the mod is refused because a texture of its own, which a pack replaces, breaks off
    // too. The mod and its nested jar give nothing, so the client's texture is not replaced and the
    // client is no reason to refuse the run.
    write(
        "client.jar",
        RawZip.write(
            List.of(
                version,
                RawZip.stored(TEXTURES + "stone.png", text("client stone")),
                RawZip.broken(TEXTURES + "x.png", 70L << 20))));
    byte[] nested = Jars.zip(Map.of(TEXTURES + "x.png", text("nested x")));
    write(
        "mods/m.jar",
        RawZip.write(
            List.of(
                RawZip.broken(TEXTURES + "y.png", 70L << 20),
                RawZip.stored("META-INF/jars/n.jar", nested))));
    write("pack.zip", Jars.zip(Map.of(TEXTURES + "y.png", text("pack y"))));
    var request =
        new AssetsRequest(
            "1.20.1", "client.jar", Optional.of("mods"), List.of("pack.zip"), "o.zip");

    assertEquals(List.of("not_a_zip mods/m.jar"), refusal(build(request)));
  }

  @Test
  void aSourceIsNotRefusedForAnEntryThatOnlyASourceBelowItGives() throws IOException {
    client();
    // The pack above holds the texture whose data breaks off after 70 MiB, and nothing above it
    // gives that name, so the pack keeps it and is refused for its size, not for its data. The
    // client below it gives the name too, which makes no difference to the pack.
    write("client.jar", clientWith(RawZip.stored(TEXTURES + "x.png", text("client x"))));
    write("pack.zip", RawZip.write(List.of(RawZip.broken(TEXTURES + "x.png", 70L << 20))));

    assertEquals(
        List.of("entry_too_large pack.zip!/" + TEXTURES + "x.png"),
        refusal(build(request(List.of("pack.zip")))));
  }

  private static byte[] clientWith(RawZip.Entry entry) {
    return RawZip.write(
        List.of(
            RawZip.stored("version.json", Jars.version("1.20.1")),
            RawZip.stored(TEXTURES + "stone.png", text("client stone")),
            entry));
  }

  @Test
  void aPackGivenTwiceIsTwoSourcesAndTheLaterOneWins() throws IOException {
    client();
    write("p.zip", Jars.zip(Map.of(TEXTURES + "p.png", text("pack"))));

    AssetsBuilt archive = built(build(request(List.of("p.zip", "p.zip"))));

    Map<String, String> entries = entriesOf(Files.readAllBytes(site.resolve("out.zip")));
    assertEquals(3, archive.entries());
    assertEquals(
        "{\"game\":\"1.20.1\",\"sources\":[{\"kind\":\"client\",\"name\":\"client.jar\","
            + "\"supplied\":1},{\"kind\":\"pack\",\"name\":\"p.zip\",\"supplied\":0},"
            + "{\"kind\":\"pack\",\"name\":\"p.zip\",\"supplied\":1}]}",
        entries.get("assembly-assets.json"));
    assertEquals("pack", entries.get(TEXTURES + "p.png"));
  }

  @Test
  void anEntryOfANestedJarPastTheBoundIsRefusedByTheNameOfTheJarAndTheJarThatHoldsIt()
      throws IOException {
    client();
    String texture = TEXTURES + "n.png";
    var request =
        new AssetsRequest("1.20.1", "client.jar", Optional.of("mods"), List.of(), "out.zip");

    write("mods/m.jar", Jars.zip(Map.of("META-INF/jars/n.jar", Jars.zeros(texture, 67_108_865L))));
    assertEquals(
        List.of("entry_too_large mods/m.jar!/META-INF/jars/n.jar!/" + texture),
        refusal(build(request)));

    // One byte fewer is the bound itself, which is kept.
    write("mods/m.jar", Jars.zip(Map.of("META-INF/jars/n.jar", Jars.zeros(texture, 67_108_864L))));
    assertEquals(3, built(build(request)).entries());
  }

  @Test
  void aFileThatChangedBetweenTheTwoReadingsIsAnIoFailureOfThatFile() throws IOException {
    client();
    write("p.zip", Jars.zip(Map.of(TEXTURES + "x.png", text("one"))));
    SourceReader survey = SourceReader.survey("1.20.1", scratch);
    survey.read(Kind.CLIENT, "client.jar", "client.jar", site.resolve("client.jar"));
    survey.read(Kind.PACK, "p.zip", "p.zip", site.resolve("p.zip"));
    survey.refuseDamagedReplaced();
    Merged merged = Merged.of(survey.sources());

    // The pack is replaced by one whose texture is longer, and then by one whose texture is
    // shorter, as if another process wrote it.
    for (String changed : List.of("one, and a little more", "o")) {
      write("p.zip", Jars.zip(Map.of(TEXTURES + "x.png", text(changed))));

      try (Scratch kept = Scratch.create(scratch)) {
        SourceReader copy = SourceReader.copy(scratch, survey.sources(), merged, kept);
        copy.read(Kind.CLIENT, "client.jar", "client.jar", site.resolve("client.jar"));
        EngineIoException failed =
            assertThrows(
                EngineIoException.class,
                () -> copy.read(Kind.PACK, "p.zip", "p.zip", site.resolve("p.zip")),
                changed);
        assertEquals("p.zip", failed.path());
      }
    }
  }

  @Test
  void aRunThatFinishedLeavesTheNameOfItsScratchFileToAnotherRunWhenItsProcessExits()
      throws IOException, InterruptedException {
    client();
    Files.createDirectories(site.resolve("out"));

    // Scratch files beside the archive are counted from zero, so a second run into the folder takes
    // the name the first one used. The first process must not remove it when it exits.
    String output = runInAnotherProcess(0, ExitRace.class, site.toString(), scratch.toString());

    assertEquals(
        "the scratch of another run",
        Files.readString(site.resolve("out").resolve(ExitRace.OTHER)),
        output);
  }

  @Test
  void aProcessThatEndsInTheMiddleOfTheWriteLeavesNoScratchFileBesideTheArchive()
      throws IOException, InterruptedException {
    Files.createDirectories(site.resolve("out"));

    runInAnotherProcess(3, ExitDuringPublish.class, site.toString());

    try (Stream<Path> files = Files.list(site.resolve("out"))) {
      assertEquals(List.of(), files.map(file -> file.getFileName().toString()).toList());
    }
  }

  @Test
  void aBuildThatStartsAfterTheProcessBeganToShutDownStillFinishes()
      throws IOException, InterruptedException {
    client();
    Files.createDirectories(site.resolve("out"));

    String output =
        runInAnotherProcess(0, BuildDuringShutdown.class, site.toString(), scratch.toString());

    assertEquals("built Done", output.strip());
    assertTrue(Files.isRegularFile(site.resolve("out").resolve("a.zip")));
  }

  // Runs the main method of a class of these tests in a process of its own, and gives what it
  // printed after checking how it ended.
  private static String runInAnotherProcess(int status, Class<?> program, String... arguments)
      throws IOException, InterruptedException {
    var command = new ArrayList<String>();
    command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
    command.add("-cp");
    command.add(System.getProperty("java.class.path"));
    command.add(program.getName());
    command.addAll(List.of(arguments));
    Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
    String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);

    assertEquals(status, process.waitFor(), output);
    return output;
  }

  @Test
  void aNestedJarThatCannotBeInflatedMakesTheJarThatHoldsItNotAZipFile() throws IOException {
    client();
    var inner = new LinkedHashMap<String, byte[]>();
    inner.put("META-INF/jars/a.jar", text("not a zip file"));
    inner.put("META-INF/jars/b.jar", Jars.zip(Map.of(TEXTURES + "b.png", text("b"))));
    byte[] intact = Jars.zip(inner);
    write("mods/m.jar", intact);
    var request =
        new AssetsRequest("1.20.1", "client.jar", Optional.of("mods"), List.of(), "out.zip");

    // Control: the first nested jar is no zip file, and is the only finding.
    assertEquals(List.of("not_a_zip mods/m.jar!/META-INF/jars/a.jar"), refusal(build(request)));

    // The jar that holds the damaged entry is not a zip file, and the jars below it are as if
    // unread, so the finding of the first nested jar is gone.
    write("mods/m.jar", Jars.damaged(intact, "META-INF/jars/b.jar"));
    assertEquals(List.of("not_a_zip mods/m.jar"), refusal(build(request)));
  }

  @Test
  void theArchiveIsAZipFileOfIntactStoredEntriesAndItsFingerprintIsTheDigestOfItsBytes()
      throws IOException {
    client();
    write("packs/pack.zip", Jars.zip(Map.of(TEXTURES + "pack.png", text("pack"))));

    AssetsBuilt archive = built(build(request(List.of("packs/pack.zip"))));

    byte[] bytes = Files.readAllBytes(site.resolve("out.zip"));
    assertEquals(Fingerprint.of(bytes).text(), archive.sha256());
    assertEquals("out.zip", archive.path());
    assertEquals(
        Map.of(
            "assembly-assets.json",
            "{\"game\":\"1.20.1\",\"sources\":[{\"kind\":\"client\",\"name\":\"client.jar\","
                + "\"supplied\":1},{\"kind\":\"pack\",\"name\":\"pack.zip\",\"supplied\":1}]}",
            TEXTURES + "pack.png",
            "pack",
            TEXTURES + "stone.png",
            "client stone"),
        entriesOf(bytes));
  }

  // Reading through a zip input stream checks each entry's size and checksum against its header.
  private static Map<String, String> entriesOf(byte[] archive) throws IOException {
    var entries = new LinkedHashMap<String, String>();
    try (var zip = new ZipInputStream(new ByteArrayInputStream(archive))) {
      for (ZipEntry entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
        assertEquals(ZipEntry.STORED, entry.getMethod(), entry.getName());
        entries.put(entry.getName(), new String(zip.readAllBytes(), StandardCharsets.UTF_8));
      }
    }
    return entries;
  }

  @Test
  void theSameSourcesGiveTheSameBytesWhereverTheyAreRead() throws IOException {
    client();
    write("pack.zip", Jars.zip(Map.of(TEXTURES + "pack.png", text("pack"))));
    AssetsBuilt first = built(build(request(List.of("pack.zip"))));
    Path elsewhere = Files.createDirectories(site.resolve("other"));
    Files.copy(site.resolve("client.jar"), elsewhere.resolve("client.jar"));
    Files.copy(site.resolve("pack.zip"), elsewhere.resolve("pack.zip"));

    Outcome<AssetsBuilt> second =
        new AssetsBuilder(elsewhere, scratch)
            .build(request(List.of("pack.zip")), (done, total) -> {});

    assertEquals(first.sha256(), built(second).sha256());
  }

  @Test
  void noScratchFileIsLeftBehindWhateverTheEndOfTheRun() throws IOException {
    client();
    write("pack.zip", Jars.zip(Map.of(TEXTURES + "pack.png", text("pack"))));
    byte[] nested = Jars.zip(Map.of(TEXTURES + "n.png", text("n")));
    write("mods/m.jar", Jars.zip(Map.of("META-INF/jars/n.jar", nested)));
    Files.createDirectories(site.resolve("occupied").resolve("inside"));
    var finishes =
        new AssetsRequest(
            "1.20.1", "client.jar", Optional.of("mods"), List.of("pack.zip"), "out.zip");
    var refused = request(List.of("missing.zip"));
    var blocked =
        new AssetsRequest("1.20.1", "client.jar", Optional.of("mods"), List.of(), "occupied");
    var nowhere =
        new AssetsRequest("1.20.1", "client.jar", Optional.empty(), List.of(), "nowhere/out.zip");

    // A run that finishes, one that refuses, one whose archive cannot be moved into place and one
    // whose folder is not there.
    build(finishes);
    build(refused);
    assertThrows(EngineIoException.class, () -> build(blocked));
    assertThrows(EngineIoException.class, () -> build(nowhere));

    assertEquals(0, count(scratch));
    try (Stream<Path> files = Files.walk(site)) {
      List<Path> left =
          files.filter(file -> file.getFileName().toString().startsWith(".ae-assets-")).toList();
      assertEquals(List.of(), left);
    }
  }

  @Test
  @DisabledOnOs(
      value = OS.WINDOWS,
      disabledReason = "The test keeps new files out of the folder with Unix permissions.")
  void theScratchFilesLieInTheFolderTheBuilderIsGiven() throws IOException {
    client();
    Set<PosixFilePermission> before = Files.getPosixFilePermissions(scratch);
    Files.setPosixFilePermissions(scratch, PosixFilePermissions.fromString("r-xr-xr-x"));
    try {
      assumeFalse(Files.isWritable(scratch), "this process writes where the mode refuses it");

      // A run that finishes keeps the entries it copies in a scratch file, and that file cannot be
      // made in the folder it is given.
      EngineIoException failed =
          assertThrows(EngineIoException.class, () -> build(request(List.of())));
      assertEquals(scratch.toString(), failed.path());
    } finally {
      Files.setPosixFilePermissions(scratch, before);
    }
  }

  @Test
  void theScratchFileHoldsOnlyTheEntriesTheArchiveHolds() throws IOException {
    client();
    // Four packs give the same texture of 3 MiB of zeros. The archive holds the last of them and
    // the stone texture of the client, so the copy keeps 3 MiB and 12 bytes and not four times
    // that.
    int size = 3 << 20;
    var packs = new ArrayList<String>();
    for (int pack = 0; pack < 4; pack++) {
      write("p" + pack + ".zip", Jars.zeros(TEXTURES + "z.png", size));
      packs.add("p" + pack + ".zip");
    }
    var inputs = new ArrayList<List<String>>();
    inputs.add(List.of("client", "client.jar"));
    packs.forEach(pack -> inputs.add(List.of("pack", pack)));

    SourceReader survey = SourceReader.survey("1.20.1", scratch);
    for (List<String> input : inputs) {
      survey.read(
          input.getFirst().equals("client") ? Kind.CLIENT : Kind.PACK,
          input.getLast(),
          input.getLast(),
          site.resolve(input.getLast()));
    }
    survey.refuseDamagedReplaced();
    Merged merged = Merged.of(survey.sources());

    try (Scratch kept = Scratch.create(scratch)) {
      SourceReader copy = SourceReader.copy(scratch, survey.sources(), merged, kept);
      for (List<String> input : inputs) {
        copy.read(
            input.getFirst().equals("client") ? Kind.CLIENT : Kind.PACK,
            input.getLast(),
            input.getLast(),
            site.resolve(input.getLast()));
      }

      assertEquals(size + "client stone".length(), kept.size());
    }
  }

  // The count of files in a folder.
  private static long count(Path folder) {
    try (Stream<Path> files = Files.list(folder)) {
      return files.count();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  @Test
  void theCodeThatBuildsTheArchiveOpensNoConnectionAndRunsNoCode()
      throws IOException, URISyntaxException {
    Path location =
        Path.of(AssetsBuilder.class.getProtectionDomain().getCodeSource().getLocation().toURI());
    List<String> forbidden =
        List.of(
            "java/net/",
            "java/lang/ClassLoader",
            "java/lang/ProcessBuilder",
            "java/lang/Process",
            "java/lang/reflect/",
            "forName",
            "java/util/ServiceLoader",
            "java/lang/invoke/VarHandle",
            "java/lang/invoke/MethodHandleProxies",
            "java/lang/foreign/",
            // Native code is loaded by `load` and `loadLibrary` of `Runtime` and of `System`.
            "loadLibrary",
            "\u0000\u0004load",
            RUNTIME);

    // The classes are in a folder of compiled classes or in the jar the build makes of them.
    if (Files.isDirectory(location)) {
      assertNoneRefersTo(location.resolve(PACKAGE), forbidden);
    } else {
      try (FileSystem jar = FileSystems.newFileSystem(location)) {
        assertNoneRefersTo(jar.getPath(PACKAGE), forbidden);
      }
    }
  }

  private static void assertNoneRefersTo(Path classes, List<String> forbidden) throws IOException {
    try (Stream<Path> files = Files.list(classes)) {
      List<Path> compiled = files.filter(file -> file.toString().endsWith(".class")).toList();
      assertFalse(compiled.isEmpty());
      for (Path file : compiled) {
        String constants = new String(Files.readAllBytes(file), StandardCharsets.ISO_8859_1);
        for (String name : forbidden) {
          // Only the guard of scratch files takes the runtime's hook; nothing else may reach it.
          boolean allowed =
              name.equals(RUNTIME) && file.getFileName().toString().equals("ScratchGuard.class");
          assertFalse(
              !allowed && constants.contains(name), file.getFileName() + " refers to " + name);
        }
      }
    }
  }

  @Test
  void aBuildTellsItsProgressAfterEachSourceOfTheLine() throws IOException {
    client();
    write("one.zip", Jars.zip(Map.of(TEXTURES + "one.png", text("one"))));
    write("two.zip", Jars.zip(Map.of(TEXTURES + "two.png", text("two"))));
    var told = new ArrayList<List<Integer>>();

    new AssetsBuilder(site, scratch)
        .build(
            request(List.of("one.zip", "two.zip")),
            (done, total) -> told.add(List.of(done, total)));

    assertEquals(List.of(List.of(1, 3), List.of(2, 3), List.of(3, 3)), told);
  }
}
