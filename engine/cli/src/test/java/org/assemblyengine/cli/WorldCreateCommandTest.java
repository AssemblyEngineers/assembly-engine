package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Exercise creation through the same command line a terminal or Studio uses.
class WorldCreateCommandTest {
  private static final List<String> CREATE =
      List.of(
          "world",
          "create",
          "hall",
          "--assembly",
          "bay",
          "--dimension",
          "minecraft:overworld",
          "--min",
          "0,-1,0",
          "--max",
          "15,15,15");
  @TempDir Path root;

  @Test
  void createsOnlyTheThreeFilesAndPlansWithOrdinaryInputs() throws IOException {
    Files.createDirectory(root.resolve(".git"));
    Files.createDirectories(root.resolve(".ae/notes"));
    Files.writeString(root.resolve("README"), "keep");
    Files.writeString(root.resolve("servers.json"), "{}");
    assertEquals(
        "Created world hall. Put designs in bay/, then run ae plan --assembly bay --snapshot <hash> --registry <hash>.\n",
        run(root, 0, CREATE));
    assertEquals("keep", Files.readString(root.resolve("README")));
    assertEquals("{}", Files.readString(root.resolve("servers.json")));
    assertEquals(
        "world hall {\n  format = 2\n  language = 1\n}\n",
        Files.readString(root.resolve("world.ae")));
    assertEquals(
        """
        assembly bay {
          dimension = "minecraft:overworld"
          bounds = { min = [0, -1, 0] max = [15, 15, 15] }
        }
        """,
        Files.readString(root.resolve("bay/assembly.ae")));
    assertEquals(
        "{\"features\":[],\"format\":2,\"world\":\"hall\"}",
        Files.readString(root.resolve(".ae-world/format.json")));
    try (var paths = Files.walk(root)) {
      assertEquals(5, paths.filter(Files::isRegularFile).count());
    }
    assertTrue(run(root, 0, List.of("world", "inspect", "--json")).contains("\"kind\":\"world\""));
    PlanHashTest.copyInputs(root);
    assertTrue(
        run(
                root,
                0,
                List.of("plan", "--assembly", "bay", "--snapshot", "bda5", "--registry", "0fd2"))
            .startsWith("planned: .ae-world/plans/p-"));
  }

  @Test
  void acceptsQueryCornersAndReportsOneJsonResult() throws IOException {
    var args = new ArrayList<>(CREATE);
    args.set(6, "sample:other/level");
    args.set(8, "-04,-0,1");
    args.add("--json");
    assertEquals("{\"assembly\":\"bay\",\"world\":\"hall\"}\n", run(root, 0, args));
    String header = Files.readString(root.resolve("bay/assembly.ae"));
    assertTrue(header.contains("min = [-4, 0, 1]"));
    assertTrue(header.contains("dimension = \"sample:other/level\""));
    args.removeLast();
    args.addFirst("--json");
    String refusal = run(root, 1, args);
    assertTrue(refusal.startsWith("{\"event\":\"failed\",\"fault\":"));
    assertTrue(refusal.contains("\"path\":\"world.ae\""));
    assertEquals(1, refusal.lines().count());
    assertEquals(header, Files.readString(root.resolve("bay/assembly.ae")));
  }

  @Test
  void formatsLongNamesAndExtremeCornersWithTheLanguageFormatter() throws IOException {
    var args = new ArrayList<>(CREATE);
    args.set(2, "a".repeat(150));
    args.set(4, "b".repeat(150));
    args.set(8, "-2147483648,-2147483648,-2147483648");
    args.set(10, "2147483647,2147483647,2147483647");
    run(root, 0, args);
    assertTrue(run(root, 0, List.of("world", "inspect", "--json")).contains("\"kind\":\"world\""));
    run(root, 0, List.of("fmt", "--check"));
  }

  @Test
  void creationCannotSelectInternalFeatures() throws IOException {
    for (String feature : List.of("shared_claims", "published_values")) {
      var command = new ArrayList<>(CREATE);
      command.addAll(List.of("--features", feature));
      run(root, 2, command);
    }
    try (var paths = Files.list(root)) {
      assertEquals(0, paths.count());
    }
  }

  @Test
  void rejectsInvalidOrMissingInputsBeforeWriting() throws IOException {
    for (String value :
        List.of(
            "../hall",
            "shared",
            "index",
            "receipts",
            "overworld",
            "0,16,0",
            "1,2",
            "2147483648,0,0")) {
      var args = new ArrayList<>(CREATE);
      int index =
          switch (value) {
            case "../hall" -> 2;
            case "shared", "index", "receipts" -> 4;
            case "overworld" -> 6;
            default -> 8;
          };
      args.set(index, value);
      run(root, 2, args);
    }
    run(root, 2, CREATE.subList(0, 5));
    var repeated = new ArrayList<>(CREATE);
    repeated.addAll(List.of("--assembly", "other"));
    run(root, 2, repeated);
    try (var files = Files.list(root)) {
      assertEquals(0, files.count());
    }
  }

  @Test
  void refusesPartialRootsAndPreservesExistingFiles() throws IOException {
    for (String path :
        List.of(
            "site.ae",
            "world.ae",
            "bay/notes",
            "other/assembly.ae",
            ".ae-world/plans/item",
            "receipts/one",
            "index/one",
            ".ae-conversion")) {
      Path work = Files.createTempDirectory(root, "new");
      Path existing = work.resolve(path);
      Files.createDirectories(existing.getParent());
      Files.writeString(existing, "keep");
      assertFalse(run(work, 1, CREATE).isEmpty());
      assertEquals("keep", Files.readString(existing));
      if (!path.equals("world.ae")) assertFalse(Files.exists(work.resolve("world.ae")));
      if (!path.startsWith(".ae-world/")) assertFalse(Files.exists(work.resolve(".ae-world")));
    }
  }

  @Test
  void refusesEnclosingRootsAndLinks() throws IOException {
    Path child = Files.createDirectories(root.resolve("work/child"));
    for (String name : List.of("world.ae", "site.ae")) {
      Files.writeString(root.resolve(name), "keep");
      var refusal = run(child, 1, CREATE);
      assertTrue(refusal.contains("../../" + name), refusal);
      Files.delete(root.resolve(name));
    }
    Files.createSymbolicLink(root.resolve("alias"), child);
    run(root.resolve("alias"), 1, CREATE);
    Files.createDirectory(child.resolve("inner"));
    Files.writeString(child.resolve("world.ae"), "keep");
    run(root.resolve("alias/inner"), 1, CREATE);
    assertFalse(Files.exists(child.resolve("inner/.ae-world")));
    Files.delete(child.resolve("world.ae"));
    Files.createSymbolicLink(child.resolve("bay"), root.resolve("missing"));
    run(child, 1, CREATE);
    assertFalse(Files.exists(child.resolve(".ae-world")));
    assertFalse(Files.exists(root.resolve("missing")));
  }

  @Test
  void refusesANestedWorldBeforeCreatingAnything() throws IOException {
    Path nested = Files.createDirectories(root.resolve("work/inner"));
    PlanHashTest.emptyWorld(nested);
    assertTrue(run(root, 1, CREATE).contains("Nested world."));
    assertFalse(Files.exists(root.resolve(".ae-world")));
    assertFalse(Files.exists(root.resolve("world.ae")));
  }

  @Test
  void distinguishesNestedSitesFromDesignsWithTheSameFilename() throws IOException {
    Path nested = Files.createDirectories(root.resolve("work/inner")).resolve("site.ae");
    Files.writeString(
        nested,
        "site hall { language = 1 dimension = \"minecraft:overworld\" "
            + "bounds = { min = [0,0,0] max = [1,1,1] } }");
    assertTrue(run(root, 1, CREATE).contains("work/inner/site.ae Nested site."));
    assertFalse(Files.exists(root.resolve(".ae-world")));
    Files.writeString(nested, "cells other {}");
    run(root, 0, CREATE);
    assertEquals("cells other {}", Files.readString(nested));
  }

  @Test
  void identifiesExtraLineBreaksWithoutChangingTheDeclaration() throws IOException {
    PlanHashTest.emptyWorld(root);
    Path format = root.resolve(".ae-world/format.json");
    String original = Files.readString(format);
    for (String ending : List.of("\n", "\r\n")) {
      Files.writeString(format, original + ending);
      var response = run(root, 0, List.of("world", "inspect", "--json"));
      assertTrue(response.contains("\"kind\":\"invalid\""));
      assertTrue(response.contains(".ae-world/format.json"));
      assertTrue(response.contains("no trailing line break"));
      assertEquals(original + ending, Files.readString(format));
    }
  }

  @Test
  void advisesAFreshDirectoryOnlyWhenNoStoreEvidenceRemains() throws IOException {
    PlanHashTest.emptyWorld(root);
    Files.delete(root.resolve(".ae-world/format.json"));
    var inspect = List.of("world", "inspect", "--json");
    assertTrue(run(root, 0, inspect).contains("run ae world create in a fresh directory"));
    Files.delete(root.resolve(".ae-world"));
    assertTrue(run(root, 0, inspect).contains("run ae world create in a fresh directory"));
    for (String kind : List.of("plans", "history", "ownership")) {
      Path evidence = Files.createDirectories(root.resolve(".ae-world").resolve(kind));
      assertFalse(run(root, 0, inspect).contains("ae world create"));
      Files.delete(evidence);
    }
    assertFalse(Files.exists(root.resolve(".ae-world/format.json")));
  }

  @Test
  void simultaneousCreatorsLeaveOneOpenableWorld() throws Exception {
    try (var pool = Executors.newFixedThreadPool(2)) {
      var first = pool.submit(() -> invoke(root, CREATE));
      var second = pool.submit(() -> invoke(root, CREATE));
      assertEquals(
          List.of(0, 1),
          List.of(first.get().status(), second.get().status()).stream().sorted().toList());
    }
    assertTrue(run(root, 0, List.of("world", "inspect", "--json")).contains("\"kind\":\"world\""));
  }

  /// The exit status and combined output of one invocation.
  private record Result(int status, String text) {}

  /// Return the text only after checking the exit status.
  private static String run(Path root, int expected, List<String> args) {
    var result = invoke(root, args);
    assertEquals(expected, result.status(), result.text());
    return result.text();
  }

  /// Keep both output streams for the assertion that reports a failed invocation.
  private static Result invoke(Path root, List<String> args) {
    var bytes = new ByteArrayOutputStream();
    var output = new PrintStream(bytes, true, StandardCharsets.UTF_8);
    int status = Ae.run(args, root, output, output);
    return new Result(status, bytes.toString(StandardCharsets.UTF_8));
  }
}
