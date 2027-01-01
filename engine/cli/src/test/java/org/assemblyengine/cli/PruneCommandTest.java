package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;
import picocli.CommandLine.Help.Ansi;

/// Pins `ae prune snapshots` as a command: its events in both renderings, the exit status of each
/// way it ends, the lines it prints, and its help. What it removes is pinned by the engine and the
/// fixtures of the contract. It also pins the help of `ae prune scene` and that its `--keep` takes
/// a whole digest only.
class PruneCommandTest {
  private static final String A = "a".repeat(64);
  private static final String B = "b".repeat(64);
  private static final String PLAN = "p-1111111111111111";

  @TempDir Path site;

  @BeforeEach
  void world() throws IOException {
    PlanHashTest.emptyWorld(site);
  }

  /// What a run of `ae` returned and wrote.
  private record Result(int status, String out, String err) {}

  private Result run(String... arguments) {
    var out = new ByteArrayOutputStream();
    var err = new ByteArrayOutputStream();

    int status =
        Ae.run(
            List.of(arguments),
            site,
            new PrintStream(out, true, StandardCharsets.UTF_8),
            new PrintStream(err, true, StandardCharsets.UTF_8));

    return new Result(
        status, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
  }

  @Test
  void aPruneThatRemovesFilesPrintsOneLineForEachInTheOrderItRemovesThem() throws IOException {
    store("snapshots", B);
    store("snapshots", A);
    journal(A);

    Result result = run("prune", "snapshots", "--abandon-fetches");

    assertEquals(0, result.status());
    assertEquals(
        "remove journal " + A + "\nremove snapshot " + A + "\nremove snapshot " + B + "\n",
        result.out());
    assertEquals("", result.err());
    assertFalse(Files.exists(site.resolve(".ae-world/snapshots/" + A + ".json")));
    assertFalse(Files.exists(site.resolve(".ae-world/fetches/" + A + ".json")));
  }

  @Test
  void aDryRunPrintsWhatWouldGoAndRemovesNothing() throws IOException {
    store("snapshots", A);

    Result result = run("prune", "snapshots", "--dry-run");

    assertEquals(0, result.status());
    assertEquals("would remove snapshot " + A + "\n", result.out());
    assertTrue(Files.exists(site.resolve(".ae-world/snapshots/" + A + ".json")));
  }

  @Test
  void aPruneWithNothingToRemoveSaysSoWithAndWithoutADryRun() {
    assertEquals("nothing to remove\n", run("prune", "snapshots").out());
    assertEquals("nothing to remove\n", run("prune", "snapshots", "--dry-run").out());
  }

  @Test
  void keepIsRepeatableAndTakesAPrefixWithOrWithoutSha256() throws IOException {
    store("snapshots", A);
    store("snapshots", B);

    Result result =
        run("prune", "snapshots", "--keep", "aaaa", "--keep", "sha256:bbbb", "--dry-run");

    assertEquals(0, result.status());
    assertEquals("nothing to remove\n", result.out());
  }

  @Test
  void theJsonStreamIsTheStartedEventWithTheRequestAndTheFinishedEventWithTheFiles()
      throws IOException {
    store("snapshots", A);
    journal(B);

    Result listed = run("--json", "prune", "snapshots", "--dry-run", "--abandon-fetches");

    assertEquals(0, listed.status());
    assertEquals(
        """
        {"abandon_fetches":true,"command":"prune snapshots","dry_run":true,"event":"started","keep":[]}
        {"dry_run":true,"event":"finished","files":[{"digest":"%s","kind":"journal"},{"digest":"%s","kind":"snapshot"}]}
        """
            .formatted(B, A),
        listed.out());
  }

  @Test
  void theStartedEventListsEachKeepByItsDigitsInTheOrderGiven() throws IOException {
    store("snapshots", A);

    Result result =
        run("--json", "prune", "snapshots", "--keep", "sha256:aa", "--keep", "a", "--dry-run");

    assertEquals(0, result.status());
    assertEquals(
        "{\"abandon_fetches\":false,\"command\":\"prune snapshots\",\"dry_run\":true,"
            + "\"event\":\"started\",\"keep\":[\"aa\",\"a\"]}\n"
            + "{\"dry_run\":true,\"event\":\"finished\",\"files\":[]}\n",
        result.out());
  }

  @Test
  void aRefusalIsExitOneWithItsFindingLineAndATextRunWritesNothingToStandardError()
      throws IOException {
    Files.createDirectories(site.resolve(".ae-world/plans/" + PLAN));
    Files.writeString(site.resolve(".ae-world/plans/" + PLAN + "/manifest.json"), "{}");

    Result text = run("prune", "snapshots");

    assertEquals(1, text.status());
    assertEquals(
        "AE8018 plan_unreadable at .ae-world/plans/"
            + PLAN
            + "/manifest.json: The file "
            + PLAN
            + " cannot be read: plan_unreadable.\n",
        text.out());
    assertEquals("", text.err());

    Result json = run("--json", "prune", "snapshots");
    assertEquals(1, json.status());
    assertTrue(
        json.out()
            .contains(
                "\"findings\":[{\"cause\":\"plan_unreadable\",\"code\":\"AE8018\",\"message\":"
                    + "\"The file "
                    + PLAN
                    + " cannot be read: plan_unreadable.\",\"name\":\""
                    + PLAN
                    + "\",\"path\":\".ae-world/plans/"
                    + PLAN
                    + "/manifest.json\"}]"),
        json.out());
  }

  // The lock another command holds is seen as the operating system shows it. A lock of this very
  // process on another channel shows as an overlapping lock, which prune counts as held.
  @Test
  void aLockAnotherCommandHoldsRefusesWithExitOneAndNamesTheCommand() throws IOException {
    Path store = Files.createDirectories(site.resolve(".ae-world/snapshots"));
    for (String lock : List.of(".prune.lock", ".fetch.lock", ".plan.lock")) {
      Files.createFile(store.resolve(lock));
    }

    try (var channel =
            FileChannel.open(
                store.resolve(".fetch.lock"), StandardOpenOption.READ, StandardOpenOption.WRITE);
        FileLock _ = channel.lock()) {
      Result result = run("prune", "snapshots");

      assertEquals(1, result.status());
      assertEquals(
          "AE8023 fetch_running at .ae-world/snapshots/.fetch.lock: The snapshots cannot be pruned"
              + " while ae fetch snapshot runs in this world: fetch_running.\n",
          result.out());
    }
  }

  @Test
  void aStoreThatIsASymbolicLinkIsRefusedWithExitOneAndItsFileStays() throws IOException {
    Path shared = Files.createDirectories(site.resolve("shared"));
    Files.writeString(shared.resolve(A + ".json"), "{}");
    Files.createSymbolicLink(site.resolve(".ae-world/snapshots"), shared);

    Result text = run("prune", "snapshots");

    assertEquals(1, text.status());
    assertEquals(
        "AE8025 store_is_link at .ae-world/snapshots: The snapshot store cannot be pruned:"
            + " store_is_link.\n",
        text.out());
    assertEquals("", text.err());
    assertTrue(Files.exists(shared.resolve(A + ".json")));

    Result json = run("--json", "prune", "snapshots", "--abandon-fetches");
    assertEquals(1, json.status());
    assertTrue(
        json.out()
            .contains(
                "\"findings\":[{\"cause\":\"store_is_link\",\"code\":\"AE8025\",\"message\":"
                    + "\"The snapshot store cannot be pruned: store_is_link.\","
                    + "\"path\":\".ae-world/snapshots\"}]"),
        json.out());
  }

  @Test
  void aFailureToReadTheStoreIsExitFourWithAFaultLine() throws IOException {
    Files.writeString(site.resolve(".ae-world/snapshots"), "in the way");

    Result result = run("prune", "snapshots");

    assertEquals(4, result.status());
    assertEquals("", result.out());
    assertTrue(result.err().startsWith("io failure .ae-world/snapshots: "), result.err());
  }

  @Test
  void theHelpIsTheLineAndTheThreeOptionsInTheContractsWords() {
    CommandLine prune = new Ae().commandLine().getSubcommands().get("prune");
    CommandLine snapshots = prune.getSubcommands().get("snapshots");

    assertEquals(
        """
        Usage: ae prune snapshots [--keep <hash>]... [--abandon-fetches] [--dry-run]
                                  [--help]
        Removes the manifests and stored snapshots that nothing keeps.
              --keep <hash>       A hash of a snapshot or manifest to keep. Given once
                                    for each.
              --abandon-fetches   Remove the journals of interrupted fetches and the
                                    tiles only they list.
              --dry-run           List what would be removed and remove nothing.
              --help              Print this help, and run nothing. Not with --json.

        Example:
          ae prune snapshots --dry-run
        """,
        snapshots.getUsageMessage(Ansi.OFF));
    assertEquals(
        """
        Usage: ae prune [--help] COMMAND
        Removes stored files that nothing in the world needs.
              --help   Print this help, and run nothing. Not with --json.
        Commands:
          snapshots  Removes the manifests and stored snapshots that nothing keeps.
          scene      Removes the scene tiles and design cells files that nothing keeps.

        Example:
          ae prune snapshots --dry-run
        """,
        prune.getUsageMessage(Ansi.OFF));
  }

  @Test
  void aKeepOfPruneSceneThatIsNotSixtyFourDigitsIsAnInvalidValueAndRemovesNothing()
      throws IOException {
    Path tile = site.resolve(".ae-world/scene/tiles/" + A + ".json");
    Files.createDirectories(tile.getParent());
    Files.writeString(tile, "{}", StandardCharsets.UTF_8);

    // One digit short of the tile's digest, which a prefix would name, and one digit more.
    for (String keep : List.of(A.substring(1), A + "a")) {
      Result result = run("--json", "prune", "scene", "--keep", keep);

      assertEquals(2, result.status(), keep);
      assertEquals("", result.out(), keep);
      assertTrue(result.err().startsWith("AE1003 invalid_value"), result.err());
      assertTrue(Files.exists(tile), keep);
    }
  }

  @Test
  void theHelpOfPruneSceneIsItsLineAndItsTwoOptions() {
    CommandLine scene =
        new Ae().commandLine().getSubcommands().get("prune").getSubcommands().get("scene");

    assertEquals(
        """
        Usage: ae prune scene [--keep <digest>]... [--dry-run] [--help]
        Removes the scene tiles and design cells files that nothing keeps.
              --keep <digest>   The digest of a tile or design cells file to keep.
                                  Given once for each.
              --dry-run         List what would be removed and remove nothing.
              --help            Print this help, and run nothing. Not with --json.

        Example:
          ae prune scene --dry-run
        """,
        scene.getUsageMessage(Ansi.OFF));
  }

  /// Stores a journal that lists no tile as stored.
  private void journal(String digest) throws IOException {
    Files.createDirectories(site.resolve(".ae-world/fetches"));
    Files.writeString(
        site.resolve(".ae-world/fetches/" + digest + ".json"),
        "{\"dimension\":\"minecraft:overworld\",\"stored\":[],\"tiles\":["
            + "{\"count_x\":1,\"count_z\":1,\"cx\":0,\"cz\":0}]}");
  }

  private void store(String directory, String digest) throws IOException {
    Files.createDirectories(site.resolve(".ae-world").resolve(directory));
    Files.writeString(site.resolve(".ae-world").resolve(directory).resolve(digest + ".json"), "{}");
  }
}
