package org.assemblyengine.engine.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.command.PruneRequest;
import org.assemblyengine.engine.command.Pruned;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.store.prune.SnapshotPruner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/// Pins what prune does where the fixtures of the contract do not reach: what it reads and what it
/// leaves unread, the file it reports when several are bad, the entries that are no files of the
/// store, and a site with no store yet.
class SnapshotPrunerTest {
  private static final PlanLayout LAYOUT = new PlanLayout(".ae/plans", "manifest.json");
  private static final String A = "a".repeat(64);
  private static final String B = "b".repeat(64);
  private static final String F = "f".repeat(64);

  @TempDir Path site;

  @Test
  void aSiteWithNoStoreHasNothingToRemoveAndGetsTheLockFiles() throws Exception {
    Pruned pruned = done(prune());

    assertEquals(List.of(), pruned.files());
    assertEquals(
        List.of(".fetch.lock", ".plan.lock", ".prune.lock"), names(site.resolve(".ae/snapshots")));
    assertEquals(List.of(".ae"), names(site));
    assertEquals(List.of("snapshots"), names(site.resolve(".ae")));
  }

  @Test
  void aDryRunRemovesNothingAndListsWhatARealRunRemoves() throws Exception {
    String tile = snapshot("a tile");
    String manifest = manifest(tile);

    Pruned listed = done(prune(request(List.of(), false, true)));
    assertTrue(listed.dryRun());
    assertEquals(
        List.of(file(Pruned.Kind.MANIFEST, manifest), file(Pruned.Kind.SNAPSHOT, tile)),
        listed.files());
    assertTrue(Files.exists(path("manifests", manifest)));
    assertTrue(Files.exists(path("snapshots", tile)));

    Pruned removed = done(prune());
    assertFalse(removed.dryRun());
    assertEquals(listed.files(), removed.files());
    assertFalse(Files.exists(path("manifests", manifest)));
    assertFalse(Files.exists(path("snapshots", tile)));
  }

  @Test
  void theKindsGoInTheOrderOfManifestsJournalsAndSnapshotsEachByDigest() throws Exception {
    // Made out of order, with digests that sort the other way round from the kinds.
    put("snapshots", F);
    put("snapshots", B);
    put("snapshots", A);
    String late = journal(List.of());
    String first = manifest(F);
    String second = manifest(B);

    Pruned pruned = done(prune(request(List.of(), true, true)));

    var expected = new ArrayList<Pruned.File>();
    List.of(first, second).stream()
        .sorted()
        .forEach(digest -> expected.add(file(Pruned.Kind.MANIFEST, digest)));
    expected.add(file(Pruned.Kind.JOURNAL, late));
    List.of(A, B, F).forEach(digest -> expected.add(file(Pruned.Kind.SNAPSHOT, digest)));
    assertEquals(expected, pruned.files());
  }

  // Prune reads a manifest as far as its members: the order of its tiles and the chunks they share
  // are for the reader that loads the snapshot, so a manifest it cannot load still keeps its tiles.
  @Test
  void aManifestWithUnorderedTilesStillKeepsItsTiles() throws Exception {
    put("snapshots", A);
    put("snapshots", B);
    String reversed =
        storeBytes(
            "manifests",
            ("{\"dimension\":\"minecraft:overworld\",\"height\":16,\"min_y\":0,\"tick\":1,"
                    + "\"tiles\":["
                    + tile(1, 0, A)
                    + ","
                    + tile(0, 0, B)
                    + "]}")
                .getBytes(StandardCharsets.UTF_8));

    Pruned pruned = done(prune(request(List.of(new DigestPrefix(reversed)), false, false)));

    assertEquals(List.of(), pruned.files());
    assertTrue(Files.exists(path("snapshots", A)));
    assertTrue(Files.exists(path("snapshots", B)));
  }

  @Test
  void aKeepOfATileKeepsThatFileAndNothingMore() throws Exception {
    String kept = snapshot("kept");
    String other = snapshot("other");

    DigestPrefix selector = DigestPrefix.parse("sha256:" + kept).orElseThrow();

    Pruned pruned = done(prune(request(List.of(selector), false, false)));

    assertEquals(List.of(file(Pruned.Kind.SNAPSHOT, other)), pruned.files());
    assertTrue(Files.exists(path("snapshots", kept)));
  }

  @Test
  void aKeepThatIsAPrefixOfAStoredSnapshotAndAManifestIsAmbiguous() throws Exception {
    put("snapshots", "1" + "a".repeat(63));
    put("manifests", "1" + "b".repeat(63));

    Finding finding = refused(prune(request(List.of(new DigestPrefix("1")), false, false)));

    assertEquals(Code.STORED_FILE, finding.code());
    assertEquals(Cause.AMBIGUOUS, finding.cause());
    assertEquals("1", ((Finding.Named) finding).name());
  }

  @Test
  void aPlanThatNamesNothingTheStoreHoldsKeepsNothingAndStopsNothing() throws Exception {
    String tile = snapshot("unused");
    plan("p-1111111111111111", "{\"info\":{\"snapshot\":\"sha256:" + A + "\"}}");

    Pruned pruned = done(prune());

    assertEquals(List.of(file(Pruned.Kind.SNAPSHOT, tile)), pruned.files());
  }

  @Test
  void aPlanKeepsItsSnapshotWhateverTheLayoutOfItsManifestJson() throws Exception {
    String kept = snapshot("kept");
    plan(
        "p-1111111111111111",
        "{\n  \"info\": {\n    \"snapshot\": \"sha256:" + kept + "\"\n  },\n  \"other\": 1\n}\n");

    assertEquals(List.of(), done(prune()).files());
  }

  @Test
  void eachPlanKeepsItsOwnSnapshot() throws Exception {
    String first = snapshot("first");
    String second = snapshot("second");
    String third = snapshot("third");
    plan("p-2222222222222222", "{\"info\":{\"snapshot\":\"sha256:" + second + "\"}}");
    plan("p-1111111111111111", "{\"info\":{\"snapshot\":\"sha256:" + first + "\"}}");

    assertEquals(List.of(file(Pruned.Kind.SNAPSHOT, third)), done(prune()).files());
  }

  @Test
  void aPlanOfANamedManifestKeepsItAndItsTiles() throws Exception {
    String tile = snapshot("tile");
    String manifest = manifest(tile);
    plan("p-1111111111111111", "{\"info\":{\"snapshot\":\"sha256:" + manifest + "\"}}");

    assertEquals(List.of(), done(prune()).files());
  }

  // An entry is a plan only by its id, `p-` and 16 lowercase hexadecimal digits: a name that is
  // close to one is read as nothing, and what it holds, readable or not, never stops prune.
  @Test
  void anEntryThatIsNoPlanIdIsNeitherReadNorRefused() throws Exception {
    String tile = snapshot("named by a scratch entry");
    for (String name :
        List.of(
            "p-1",
            "p-111111111111111",
            "p-11111111111111111",
            "p-AAAAAAAAAAAAAAAA",
            "p-1111111111111111.tmp",
            "xp-1111111111111111",
            "publish0.tmp")) {
      plan(name, "{\"info\":{\"snapshot\":\"sha256:" + tile + "\"}}");
    }
    Files.createDirectories(site.resolve(".ae/plans/p-gggggggggggggggg"));

    Pruned pruned = done(prune());

    assertEquals(List.of(file(Pruned.Kind.SNAPSHOT, tile)), pruned.files());
  }

  @Test
  void aPlanDirectoryWithNoManifestJsonIsAnUnreadablePlan() throws Exception {
    Files.createDirectories(site.resolve(".ae/plans/p-1111111111111111"));

    Finding finding = refused(prune());

    assertEquals(Code.ENVIRONMENT_UNREADABLE, finding.code());
    assertEquals(Cause.PLAN_UNREADABLE, finding.cause());
    assertEquals("p-1111111111111111", ((Finding.Named) finding).name());
    assertEquals(
        new Place.WholeFile(".ae/plans/p-1111111111111111/manifest.json"), finding.place());
  }

  @Test
  void aPlanIdThatIsAFileIsAnUnreadablePlan() throws Exception {
    Files.createDirectories(site.resolve(".ae/plans"));
    Files.writeString(site.resolve(".ae/plans/p-2222222222222222"), "{}");

    assertEquals("p-2222222222222222", ((Finding.Named) refused(prune())).name());
  }

  @Test
  void whenSeveralPlansAreBadTheFirstByNameIsReported() throws Exception {
    plan("p-3333333333333333", "{}");
    plan("p-2222222222222222", "{}");

    assertEquals("p-2222222222222222", ((Finding.Named) refused(prune())).name());
  }

  @Test
  void whenSeveralJournalsAreBadTheFirstByNameIsReported() throws Exception {
    put("fetches", F);
    put("fetches", B);

    Finding finding = refused(prune());

    assertEquals(Code.ENVIRONMENT_UNREADABLE, finding.code());
    assertEquals(Cause.JOURNAL_UNREADABLE, finding.cause());
    assertEquals(B, ((Finding.Named) finding).name());
    assertEquals(new Place.WholeFile(".ae/fetches/" + B + ".json"), finding.place());
  }

  @Test
  void whenSeveralManifestsAreBadTheFirstByNameIsReported() throws Exception {
    put("manifests", F);
    put("manifests", B);

    Finding finding = refused(prune());

    assertEquals(Code.MANIFEST, finding.code());
    assertEquals(Cause.MISNAMED, finding.cause());
    assertEquals(B, ((Finding.Named) finding).name());
  }

  @Test
  void aKeepThatNamesNothingIsReportedBeforeAnyBadFileAndTheFirstKeepWins() throws Exception {
    plan("p-1111111111111111", "{}");

    Finding unknown =
        refused(
            prune(request(List.of(new DigestPrefix("2"), new DigestPrefix("1")), false, false)));

    assertEquals(Code.STORED_FILE, unknown.code());
    assertEquals(Cause.UNKNOWN, unknown.cause());
    assertEquals("2", ((Finding.Named) unknown).name());
  }

  @Test
  void anUnreadableJournalRefusesPruneEvenWhenFetchesAreAbandoned() throws Exception {
    put("fetches", A);

    Finding finding = refused(prune(request(List.of(), true, false)));

    assertEquals(Cause.JOURNAL_UNREADABLE, finding.cause());
  }

  @Test
  void aJournalIsCanonicalJsonWithItsThreeMembersAndNoOtherForm() {
    String ok =
        "{\"dimension\":\"minecraft:overworld\",\"stored\":[],\"tiles\":[" + box(0, 0) + "]}";
    String spaced = ok.replace(",\"stored\"", ", \"stored\"");
    String extra = ok.replace("{\"dimension\"", "{\"extra\":1,\"dimension\"");
    String capitals =
        "{\"dimension\":\"minecraft:overworld\",\"stored\":["
            + tile(0, 0, "A".repeat(64))
            + "],\"tiles\":["
            + box(0, 0)
            + "]}";
    String noTiles = "{\"dimension\":\"minecraft:overworld\",\"stored\":[],\"tiles\":[]}";
    String wide = ok.replace("\"count_x\":1", "\"count_x\":2113");
    String far = ok.replace("\"cx\":0", "\"cx\":1875001");
    String dimension = ok.replace("minecraft:overworld", "overworld");
    String noStored = "{\"dimension\":\"minecraft:overworld\",\"tiles\":[" + box(0, 0) + "]}";
    String short63 =
        "{\"dimension\":\"minecraft:overworld\",\"stored\":["
            + tile(0, 0, "a".repeat(63))
            + "],\"tiles\":["
            + box(0, 0)
            + "]}";
    String strayTile =
        "{\"dimension\":\"minecraft:overworld\",\"stored\":[{\"box\":"
            + box(0, 0)
            + ",\"digest\":\""
            + A
            + "\",\"extra\":1}],\"tiles\":["
            + box(0, 0)
            + "]}";

    assertTrue(FetchJournal.read(ok.getBytes(StandardCharsets.UTF_8)).isPresent());
    String stored =
        "{\"dimension\":\"minecraft:overworld\",\"stored\":["
            + tile(0, 0, A)
            + "],\"tiles\":["
            + box(0, 0)
            + "]}";
    assertEquals(
        List.of(A),
        FetchJournal.read(stored.getBytes(StandardCharsets.UTF_8)).orElseThrow().stored().stream()
            .map(FetchJournal.Stored::digest)
            .toList());
    // The box of a stored tile is held to the ranges of a box too, as the box of a requested one
    // is.
    String storedFar = journalStoring("{\"count_x\":1,\"count_z\":1,\"cx\":1875001,\"cz\":0}");
    String storedNoCount = journalStoring("{\"count_x\":0,\"count_z\":1,\"cx\":0,\"cz\":0}");
    String storedWide = journalStoring("{\"count_x\":1,\"count_z\":2113,\"cx\":0,\"cz\":0}");
    String storedBelow = journalStoring("{\"count_x\":1,\"count_z\":1,\"cx\":0,\"cz\":-1875001}");
    assertTrue(
        FetchJournal.read(
                journalStoring("{\"count_x\":2112,\"count_z\":1,\"cx\":-1875000,\"cz\":1875000}")
                    .getBytes(StandardCharsets.UTF_8))
            .isPresent());
    for (String bad :
        List.of(
            spaced,
            extra,
            capitals,
            noTiles,
            wide,
            far,
            dimension,
            noStored,
            short63,
            strayTile,
            storedFar,
            storedNoCount,
            storedWide,
            storedBelow)) {
      assertTrue(FetchJournal.read(bad.getBytes(StandardCharsets.UTF_8)).isEmpty(), bad);
    }
  }

  private static String journalStoring(String box) {
    return "{\"dimension\":\"minecraft:overworld\",\"stored\":[{\"box\":"
        + box
        + ",\"digest\":\""
        + A
        + "\"}],\"tiles\":["
        + box(0, 0)
        + "]}";
  }

  // A digest-named directory, a link to a directory and a link to nothing are no file of the store:
  // a --keep that names only one of them names no file, and nothing is read or removed through it.
  @Test
  void aKeepThatNamesOnlyADirectoryOrABrokenLinkNamesNoFile() throws Exception {
    assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"));
    snapshot("other");
    Path directories = Files.createDirectories(site.resolve("directories"));
    Files.createDirectories(path("manifests", A));
    Files.createDirectories(path("snapshots", B));
    Files.createSymbolicLink(path("snapshots", "c".repeat(64)), directories);
    Files.createSymbolicLink(path("snapshots", "d".repeat(64)), site.resolve("nowhere"));

    for (String prefix : List.of("aaaa", "bbbb", "cccc", "dddd")) {
      Finding finding = refused(prune(request(List.of(new DigestPrefix(prefix)), false, false)));

      assertEquals(Code.STORED_FILE, finding.code(), prefix);
      assertEquals(Cause.UNKNOWN, finding.cause(), prefix);
      assertEquals(prefix, ((Finding.Named) finding).name());
    }
    assertTrue(Files.isDirectory(path("manifests", A)));
    assertTrue(Files.isDirectory(path("snapshots", B)));
  }

  // The names that share a prefix are counted whatever they are, so a file beside a broken link
  // makes the selector ambiguous and not the file.
  @Test
  void aKeepThatNamesARealFileAndABrokenLinkIsAmbiguous() throws Exception {
    assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"));
    snapshot("other");
    put("snapshots", "7" + "a".repeat(63));
    Files.createSymbolicLink(path("snapshots", "7" + "b".repeat(63)), site.resolve("nowhere"));

    Finding finding = refused(prune(request(List.of(new DigestPrefix("7")), false, false)));

    assertEquals(Cause.AMBIGUOUS, finding.cause());
  }

  // A link to a file named by a digest is a file of its own name, so a --keep that names it keeps
  // it, and what it points at is not touched.
  @Test
  void aKeepThatNamesALinkToAFileKeepsTheLink() throws Exception {
    assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"));
    Path target = Files.writeString(site.resolve("target.json"), "target");
    String other = snapshot("other");
    Files.createSymbolicLink(path("snapshots", A), target);

    Pruned pruned = done(prune(request(List.of(new DigestPrefix("aaaa")), false, true)));

    assertEquals(List.of(file(Pruned.Kind.SNAPSHOT, other)), pruned.files());
    assertTrue(Files.isSymbolicLink(path("snapshots", A)));
    assertEquals("target", Files.readString(target));
  }

  @Test
  void aDirectoryWhereAPlansManifestJsonShouldBeIsAnUnreadablePlan() throws Exception {
    Files.createDirectories(site.resolve(".ae/plans/p-1111111111111111/manifest.json"));

    Finding finding = refused(prune());

    assertEquals(Cause.PLAN_UNREADABLE, finding.cause());
    assertEquals("p-1111111111111111", ((Finding.Named) finding).name());
  }

  // A named pipe would block a read for ever while all three locks are held, so it is never opened.
  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  void aNamedPipeWhereAPlansManifestJsonShouldBeIsAnUnreadablePlanAndIsNeverOpened()
      throws Exception {
    Path plan = Files.createDirectories(site.resolve(".ae/plans/p-1111111111111111"));
    Process made = new ProcessBuilder("mkfifo", plan.resolve("manifest.json").toString()).start();
    assumeTrue(made.waitFor() == 0, "no mkfifo");

    Finding finding = refused(prune());

    assertEquals(Cause.PLAN_UNREADABLE, finding.cause());
  }

  // Removing in a directory the process may not write fails on the first file, and says which.
  @Test
  void aFileThatCannotBeRemovedIsAnIoFailureAndStays() throws Exception {
    assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"));
    String tile = snapshot("stays");
    Path store = site.resolve(".ae/snapshots");
    for (String lock : List.of(".fetch.lock", ".plan.lock", ".prune.lock")) {
      Files.createFile(store.resolve(lock));
    }
    Files.setPosixFilePermissions(store, PosixFilePermissions.fromString("r-xr-xr-x"));
    try {
      assumeFalse(Files.isWritable(store), "a process that may write whatever the mode says");

      EngineIoException failure = assertThrows(EngineIoException.class, this::prune);

      assertEquals(".ae/snapshots/" + tile + ".json", failure.path());
      assertTrue(Files.exists(path("snapshots", tile)));
    } finally {
      Files.setPosixFilePermissions(store, PosixFilePermissions.fromString("rwxr-xr-x"));
    }
  }

  // Another site may share a store through a link, and a plan of that site may name a file this
  // prune would remove, so prune takes no lock, reads nothing and removes nothing through one.
  @Test
  void aStoreReachedThroughASymbolicLinkIsRefusedBeforeAnythingIsLockedReadOrRemoved()
      throws Exception {
    assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"));
    for (String directory : List.of(".ae/snapshots", ".ae/manifests", ".ae/fetches")) {
      Path shared = Files.createDirectories(site.resolve("shared" + directory.substring(4)));
      Files.writeString(shared.resolve(A + ".json"), "{}");
      Path own = Files.createDirectories(site.resolve("own" + directory.substring(4)));
      Files.createDirectories(own.resolve(".ae"));
      Files.createSymbolicLink(own.resolve(directory), shared);

      Finding finding =
          refused(new SnapshotPruner(own, LAYOUT).prune(request(List.of(), true, false)));

      assertLinked(finding, directory);
      assertEquals(List.of(A + ".json"), names(shared), directory);
      assertEquals(List.of(directory.substring(4)), names(own.resolve(".ae")), directory);
    }
  }

  @Test
  void aLinkedDotAeIsRefusedAndTheFirstLinkInTheOrderOfDotAeSnapshotsManifestsFetchesIsNamed()
      throws Exception {
    assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"));
    Path shared = Files.createDirectories(site.resolve("shared"));
    Path home = Files.createDirectories(site.resolve("home"));
    Files.createSymbolicLink(home.resolve(".ae"), shared);
    assertLinked(
        refused(new SnapshotPruner(home, LAYOUT).prune(request(List.of(), false, false))), ".ae");
    assertEquals(List.of(), names(shared));

    Path own = Files.createDirectories(site.resolve("own/.ae"));
    for (String name : List.of("fetches", "manifests", "snapshots")) {
      Files.createSymbolicLink(own.resolve(name), shared);
    }
    Path root = own.getParent();
    assertLinked(
        refused(new SnapshotPruner(root, LAYOUT).prune(request(List.of(), false, false))),
        ".ae/snapshots");
    Files.delete(own.resolve("snapshots"));
    assertLinked(
        refused(new SnapshotPruner(root, LAYOUT).prune(request(List.of(), false, false))),
        ".ae/manifests");
    Files.delete(own.resolve("manifests"));
    assertLinked(
        refused(new SnapshotPruner(root, LAYOUT).prune(request(List.of(), false, false))),
        ".ae/fetches");
  }

  // Only a link to a file counts as a file of the store; a link to a directory or to nothing is
  // neither removed nor followed.
  @Test
  void aLinkInTheStoreToADirectoryOrToNothingIsNoFileOfIt() throws Exception {
    assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"));
    Path elsewhere = Files.createDirectories(site.resolve("elsewhere"));
    Files.createDirectories(site.resolve(".ae/snapshots"));
    Files.createSymbolicLink(path("snapshots", A), elsewhere);
    Files.createSymbolicLink(path("snapshots", B), site.resolve("nowhere"));

    assertEquals(List.of(), done(prune()).files());
    assertTrue(Files.isSymbolicLink(path("snapshots", A)));
    assertTrue(Files.isSymbolicLink(path("snapshots", B)));
  }

  // `.ae` is checked before the directories it holds, so when it is a link to a directory whose own
  // `snapshots` is a link too, the finding names `.ae`.
  @Test
  void aLinkedDotAeIsNamedBeforeALinkedDirectoryBehindIt() throws Exception {
    assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"));
    Path elsewhere = Files.createDirectories(site.resolve("elsewhere"));
    Path shared = Files.createDirectories(site.resolve("shared/.ae"));
    Files.createSymbolicLink(shared.resolve("snapshots"), elsewhere);
    Path home = Files.createDirectories(site.resolve("home"));
    Files.createSymbolicLink(home.resolve(".ae"), shared);

    Finding finding =
        refused(new SnapshotPruner(home, LAYOUT).prune(request(List.of(), false, false)));

    assertLinked(finding, ".ae");
  }

  private static void assertLinked(Finding finding, String link) {
    assertInstanceOf(Finding.Plain.class, finding, link);
    assertEquals(Code.SNAPSHOT_PRUNE, finding.code(), link);
    assertEquals(Cause.STORE_IS_LINK, finding.cause(), link);
    assertEquals(new Place.WholeFile(link), finding.place());
  }

  @Test
  void aStoredSnapshotIsRemovedUnreadAndNamesThatAreNoDigestAreNotPrunes() throws Exception {
    String garbage = snapshot("not a snapshot");
    Path store = site.resolve(".ae/snapshots");
    Files.writeString(store.resolve("notes.json"), "notes");
    Files.writeString(store.resolve(A + ".json.tmp"), "temporary");
    Files.writeString(store.resolve(A.toUpperCase(Locale.ROOT) + ".json"), "capitals");
    Files.createDirectories(store.resolve(B + ".json"));
    Files.writeString(store.resolve(B + ".json").resolve("inner"), "inside");

    Pruned pruned = done(prune());

    assertEquals(List.of(file(Pruned.Kind.SNAPSHOT, garbage)), pruned.files());
    assertEquals(
        List.of(
            ".fetch.lock",
            ".plan.lock",
            ".prune.lock",
            A.toUpperCase(Locale.ROOT) + ".json",
            A + ".json.tmp",
            B + ".json",
            "notes.json"),
        names(store));
  }

  // A link named by a digest is a file of its own name: prune removes the link and leaves what it
  // points at.
  @Test
  void aSymbolicLinkIsRemovedAsAFileOfItsOwnNameAndItsTargetStays() throws Exception {
    assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"));
    Path outside = Files.writeString(site.resolve("elsewhere.json"), "target");
    Files.createDirectories(site.resolve(".ae/snapshots"));
    Files.createSymbolicLink(path("snapshots", A), outside);

    Pruned pruned = done(prune());

    assertEquals(List.of(file(Pruned.Kind.SNAPSHOT, A)), pruned.files());
    assertFalse(Files.exists(path("snapshots", A), LinkOption.NOFOLLOW_LINKS));
    assertEquals("target", Files.readString(outside));
  }

  @Test
  void aTileOnlyAJournalListsIsKeptUnlessFetchesAreAbandoned() throws Exception {
    String tile = snapshot("stored by a fetch");
    String journal = journal(List.of(tile));

    assertEquals(List.of(), done(prune()).files());

    Pruned abandoned = done(prune(request(List.of(), true, false)));
    assertEquals(
        List.of(file(Pruned.Kind.JOURNAL, journal), file(Pruned.Kind.SNAPSHOT, tile)),
        abandoned.files());
  }

  @Test
  void aKeepOfAManifestKeepsItsTilesAndATileAnotherManifestListsToo() throws Exception {
    String shared = snapshot("shared");
    String own = snapshot("own");
    String kept = manifest(shared, own);
    String dropped = manifest(shared);

    Pruned pruned = done(prune(request(List.of(new DigestPrefix(kept)), false, false)));

    assertEquals(List.of(file(Pruned.Kind.MANIFEST, dropped)), pruned.files());
    assertTrue(Files.exists(path("snapshots", shared)));
    assertTrue(Files.exists(path("snapshots", own)));
  }

  @Test
  void aStoreThatIsAFileIsAnIoFailureAndNotARefusal() throws Exception {
    Files.createDirectories(site.resolve(".ae"));
    Files.writeString(site.resolve(".ae/snapshots"), "in the way");

    assertThrows(EngineIoException.class, this::prune);
  }

  // ---------------------------------------------------------------------------------------------

  private Outcome<Pruned> prune() throws Exception {
    return prune(request(List.of(), false, false));
  }

  private Outcome<Pruned> prune(PruneRequest request) throws Exception {
    return new SnapshotPruner(site, LAYOUT).prune(request);
  }

  private static PruneRequest request(
      List<DigestPrefix> keep, boolean abandonFetches, boolean dryRun) {
    return new PruneRequest(keep, abandonFetches, dryRun);
  }

  private static Pruned done(Outcome<Pruned> outcome) {
    assertInstanceOf(Outcome.Done.class, outcome);
    return ((Outcome.Done<Pruned>) outcome).value();
  }

  private static Finding refused(Outcome<Pruned> outcome) {
    assertInstanceOf(Outcome.Refused.class, outcome);
    var refused = (Outcome.Refused<Pruned>) outcome;
    assertEquals(1, refused.findings().size());
    return refused.findings().getFirst();
  }

  private static Pruned.File file(Pruned.Kind kind, String digest) {
    return new Pruned.File(kind, digest);
  }

  private Path path(String directory, String digest) {
    return site.resolve(".ae").resolve(directory).resolve(digest + ".json");
  }

  /// Stores a file of the directory under the digest of its bytes and returns the digest.
  private String storeBytes(String directory, byte[] bytes) throws IOException {
    String digest = StoreReader.digest(bytes);
    put(directory, digest, bytes);
    return digest;
  }

  /// Stores a file under a name of the test's choosing, with contents that are no manifest, no
  /// journal and no snapshot, so that a reader of the directory refuses it.
  private void put(String directory, String name) throws IOException {
    put(directory, name, ("bytes of " + name).getBytes(StandardCharsets.UTF_8));
  }

  private void put(String directory, String name, byte[] bytes) throws IOException {
    Files.createDirectories(site.resolve(".ae").resolve(directory));
    Files.write(path(directory, name), bytes);
  }

  /// Stores a stored snapshot, which prune never reads, and returns its digest.
  private String snapshot(String contents) throws IOException {
    return storeBytes("snapshots", contents.getBytes(StandardCharsets.UTF_8));
  }

  /// Stores a manifest that lists the digests as tiles, each a 1 by 1 box in a row, and returns its
  /// digest.
  private String manifest(String... tiles) throws IOException {
    var listed = new ArrayList<String>();
    for (int i = 0; i < tiles.length; i++) {
      listed.add(tile(i, 0, tiles[i]));
    }
    String json =
        "{\"dimension\":\"minecraft:overworld\",\"height\":16,\"min_y\":0,\"tick\":1,\"tiles\":["
            + String.join(",", listed)
            + "]}";
    return storeBytes("manifests", json.getBytes(StandardCharsets.UTF_8));
  }

  private static String tile(int cx, int cz, String digest) {
    return "{\"box\":" + box(cx, cz) + ",\"digest\":\"" + digest + "\"}";
  }

  private static String box(int cx, int cz) {
    return "{\"count_x\":1,\"count_z\":1,\"cx\":" + cx + ",\"cz\":" + cz + "}";
  }

  /// Stores a journal that lists the digests as stored tiles and returns its digest.
  private String journal(List<String> stored) throws IOException {
    var tiles = new ArrayList<String>();
    for (int i = 0; i < stored.size(); i++) {
      tiles.add(tile(i, 0, stored.get(i)));
    }
    String json =
        "{\"dimension\":\"minecraft:overworld\",\"stored\":["
            + String.join(",", tiles)
            + "],\"tiles\":["
            + box(0, 0)
            + "]}";
    return storeBytes("fetches", json.getBytes(StandardCharsets.UTF_8));
  }

  private void plan(String id, String manifestJson) throws IOException {
    Path directory = Files.createDirectories(site.resolve(".ae/plans").resolve(id));
    Files.writeString(directory.resolve("manifest.json"), manifestJson);
  }

  private static List<String> names(Path directory) throws IOException {
    try (Stream<Path> listed = Files.list(directory)) {
      return listed.map(entry -> entry.getFileName().toString()).sorted().toList();
    }
  }
}
