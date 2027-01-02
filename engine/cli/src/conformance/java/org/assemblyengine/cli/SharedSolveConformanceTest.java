package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.engine.index.IndexSites;
import org.assemblyengine.engine.plan.element.SolvedData;
import org.assemblyengine.engine.solve.WholeOwnership;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine.Help.Ansi;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/// Both assemblies have the same local element. Only the sibling has an unreadable answer.
class SharedSolveConformanceTest {
  @TempDir Path root;

  @BeforeEach
  void install() throws IOException {
    LinkSite.layWorld(root, "line main {}\n", "");
    installHistory(root);
    var sibling = root.resolve("amber");
    Files.copy(root.resolve("bay/lines.ae"), sibling.resolve("lines.ae"));
    Files.createDirectories(sibling.resolve("data/solved"));
    Files.writeString(sibling.resolve("data/solved/main.answer"), "invalid");
  }

  private static void installHistory(Path root) throws IOException {
    var header = root.resolve("world.ae");
    Files.writeString(header, Files.readString(header).replace("town", "hall"));
    Files.writeString(
        root.resolve(".ae-world/format.json"),
        "{\"features\":[\"shared_claims\"],\"format\":2,\"world\":\"hall\"}");
    var sibling = Files.createDirectories(root.resolve("amber"));
    Files.writeString(
        sibling.resolve("assembly.ae"),
        "assembly amber { dimension = \"minecraft:overworld\" "
            + "bounds = { min = [0,0,0] max = [15,15,15] } }");
    Files.writeString(
        root.resolve("world.ae"), "\nyields amber { to = [bay] }\n", StandardOpenOption.APPEND);
    IndexSites.installSharedApply(root);
  }

  @Test
  void workerAndReviewUseTheCheckedSharedReceiptBoundary(@TempDir Path world) throws IOException {
    var site = BuilderSite.installWorld(world);
    installHistory(world);
    Files.createFile(world.resolve(".ae-world/ownership/lock"));
    site.design("stamp a { box = { min = [0,64,0] max = [7,64,0] } }");
    var run =
        CaseFiles.run(
            LinkSite.command(
                world,
                "--json",
                "solve",
                "bay.a",
                "--component",
                BuilderSite.COMPONENT,
                "--solver",
                "whole"),
            world);
    assertEquals(0, run.status(), run::printed);
    var result = new ObjectMapper().readTree(run.out().lines().toList().getLast()).path("result");
    var staged = world.resolve(".ae-world/jobs").resolve(result.path("job").asString());
    var solution = SolvedData.read(Files.readAllBytes(staged.resolve("solution"))).orElseThrow();
    var proof =
        assertInstanceOf(WholeOwnership.Complete.class, solution.wholeOwnership().orElseThrow());
    assertEquals(1, proof.through());
    assertEquals("", new String(solution.payload(), StandardCharsets.UTF_8));
    checkReview(world, world, result);
  }

  @Test
  void explicitAndStaleSolvesOfferOnlyTheSelectedAssemblyFromInsideItsSibling() throws IOException {
    var sibling = root.resolve("amber");
    var before = CaseFiles.read(sibling);
    for (var arguments :
        List.of(
            List.of("bay.main", "--component", "test.line", "--solver", "line"),
            List.of("--assembly", "bay", "main", "--component", "test.line", "--solver", "line"),
            List.of("--assembly", "bay", "--stale"))) {
      var run = solve(sibling, arguments);
      assertEquals(0, run.status(), run::printed);
      var last = new ObjectMapper().readTree(run.out().lines().toList().getLast());
      assertEquals("finished", last.path("event").asString(), run::printed);
      var stale = arguments.contains("--stale");
      if (stale) assertEquals(1, last.path("review").size(), run::printed);
      var result = stale ? last.path("review").get(0) : last.path("result");
      var solved = result.at("/edit/documentChanges/0");
      assertEquals("solvedFile", solved.path("kind").asString(), run::printed);
      assertEquals(
          root.toRealPath().resolve("bay/data/solved/main.answer").toUri().toString(),
          solved.path("newUri").asString());
      assertTrue(result.toString().contains("/bindings/bay.json"), run::printed);
      assertFalse(run.out().contains("amber"), run::printed);
      checkReview(root, sibling, result);
      assertFalse(Files.exists(root.resolve(".ae-world/ownership/lock")));
      assertFalse(Files.exists(root.resolve("bay/data/solved/main.answer")));
      CaseFiles.assertSameFiles(before, CaseFiles.read(sibling));
    }
  }

  @Test
  void rejectsUnknownAndConflictingSelectionsBeforeStartingAJob() throws IOException {
    var before = CaseFiles.read(root);
    for (var arguments :
        List.of(
            List.of("other.main", "--component", "test.line", "--solver", "line"),
            List.of(
                "--assembly", "bay", "amber.main", "--component", "test.line", "--solver", "line"),
            List.of("--assembly", "other", "--stale"))) {
      var run = solve(root, arguments);
      assertEquals(1, run.status(), run::printed);
      assertFalse(Files.exists(root.resolve(".ae-world/jobs")));
      CaseFiles.assertSameFiles(before, CaseFiles.read(root));
    }
  }

  /// The job selects the assembly even if check-solve starts in a sibling's directory.
  private static void checkReview(Path root, Path directory, JsonNode result) throws IOException {
    var json = new ObjectMapper();
    var request = json.createObjectNode();
    request.putObject("open");
    request.putArray("offers").add(result);
    var output = new ByteArrayOutputStream();
    var error = new ByteArrayOutputStream();
    int status =
        Ae.run(
            LinkSite.command(root, "--json", "check-solve"),
            directory,
            new ByteArrayInputStream(json.writeValueAsBytes(request)),
            new Ae.Output(
                new PrintStream(output, true, StandardCharsets.UTF_8),
                new PrintStream(error, true, StandardCharsets.UTF_8),
                Ansi.OFF));
    var text = output.toString(StandardCharsets.UTF_8);
    assertEquals(0, status, () -> text + error.toString(StandardCharsets.UTF_8));
    assertEquals("approved", json.readTree(text).path("event").asString(), text);
  }

  private CaseFiles.Run solve(Path directory, List<String> arguments) throws IOException {
    var command = new ArrayList<>(List.of("--json", "solve"));
    command.addAll(arguments);
    return CaseFiles.run(LinkSite.command(root, command.toArray(String[]::new)), directory);
  }
}
