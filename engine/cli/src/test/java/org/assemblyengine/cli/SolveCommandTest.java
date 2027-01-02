package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.Engine;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Runs the command with a registered solver in its child process.
class SolveCommandTest {
  private static final int WAIT_ATTEMPTS = 3000;
  private static final int POLL_MILLIS = 10;
  private static final long SECOND_INTERRUPT_MILLIS = 6000;
  private static final long MIN_CANCEL_SECONDS = 9;
  private static final long MAX_CANCEL_SECONDS = 15;
  private static final long INTERRUPT_OBSERVATION_MILLIS = 250;
  @TempDir Path site;

  @Test
  void helpAndUsageAreDecidedBeforeReadingTheSite() {
    var out = new ByteArrayOutputStream();
    var err = new ByteArrayOutputStream();
    assertEquals(
        0, Ae.run(List.of("solve", "--help"), site, new PrintStream(out), new PrintStream(err)));
    assertEquals(
        """
        Usage: ae solve ([--assembly <name>] <element> --component <id> --solver <name> | --assembly <name> --stale) [--snapshot <hash>] [--registry <hash>] [--help]
        Runs one solver and saves its result for review.
              --assembly <name>  Required for a local element name or --stale.
              --component <id>   The component that registers the solver.
              --solver <name>    The solver to run.
              --stale            Solve every pending element instead, as one review set.
              --snapshot <hash>  The stored snapshot or manifest, by a hash prefix.
              --registry <hash>  The stored registry dump, by a hash prefix.
              --help             Print this help, and run nothing. Not with --json.
        Use ae --short before the command word for one line per finding.

        Example:
          ae solve --assembly bay melody --component sample.chime --solver tune
        """,
        out.toString(StandardCharsets.UTF_8));
    out.reset();
    assertEquals(
        2,
        Ae.run(
            List.of("--json", "solve", "track", "--component", "--bad"),
            site,
            new PrintStream(out),
            new PrintStream(err)));
    assertTrue(err.toString(StandardCharsets.UTF_8).contains("unknown_option"));
    assertEquals("", out.toString(StandardCharsets.UTF_8));
    assertTrue(Files.notExists(site.resolve(".ae-world")));
  }

  @Test
  void ordinaryOfferUsesOnePhysicalWorldRootForTheWorkerAndReview() throws Exception {
    var parent = Files.createDirectory(site.resolve("parent"));
    var link = Files.createSymbolicLink(site.resolve("alias"), parent);
    site = Files.createDirectory(link.resolve("world"));
    install();
    Files.writeString(site.resolve("solve-done"), "");
    var output = new ByteArrayOutputStream();
    int exit =
        Ae.run(
            List.of(
                "--json",
                "solve",
                "bay.track",
                "--component",
                "fixture.transport",
                "--solver",
                "route"),
            site,
            new PrintStream(output),
            new PrintStream(output));
    String events = output.toString(StandardCharsets.UTF_8);
    assertEquals(0, exit, events);
    var uri = WorkerResult.fileUri(site.toRealPath().resolve("bay/track.ae")).value();
    assertTrue(events.contains("\"designUri\":\"" + uri + "\""), events);
    assertTrue(events.contains("\"kind\":\"solutionBindings\""), events);
  }

  @Test
  void retainsACompletedSolutionAndReportsItsResult() throws Exception {
    install();
    Files.writeString(site.resolve("solve-done"), "");
    Files.writeString(site.resolve("solve-extra-files"), "");
    var out = new ByteArrayOutputStream();
    var err = new ByteArrayOutputStream();
    int status =
        Ae.run(
            List.of(
                "--json",
                "solve",
                "bay.track",
                "--component",
                "fixture.transport",
                "--solver",
                "route"),
            site,
            new PrintStream(out),
            new PrintStream(err));

    assertEquals(0, status, err.toString(StandardCharsets.UTF_8));
    String output = out.toString(StandardCharsets.UTF_8);
    assertTrue(output.contains("\"event\":\"started\""));
    assertTrue(output.contains("\"element\":\"bay.track\""), output);
    assertTrue(output.contains("\"outcome\":\"done\""));
    Path jobs = site.resolve(".ae-world/jobs");
    String id = Files.readString(jobs.resolve("serve-1")).trim();
    byte[] envelope = Files.readAllBytes(jobs.resolve(id).resolve("solution"));
    var payload = Engine.solvedPayload(envelope, "answer");
    byte[] data = new byte[payload.remaining()];
    payload.get(data);
    assertArrayEquals(new byte[] {1, 2, 3}, data);
    String result = Files.readString(jobs.resolve(id).resolve("result.json"));
    assertTrue(result.endsWith("\n"));
    assertTrue(
        result.contains(
            "\"files\":[\".ae-world/jobs/"
                + id
                + "/a\",\".ae-world/jobs/"
                + id
                + "/bindings.json\",\".ae-world/jobs/"
                + id
                + "/evidence.json\",\".ae-world/jobs/"
                + id
                + "/nested/z\",\".ae-world/jobs/"
                + id
                + "/solution\"]"),
        result);
    assertEquals("", err.toString(StandardCharsets.UTF_8));
  }

  @Test
  void solverReadsPresentRecordFieldsAndSeesOmittedFieldsAsAbsent() throws Exception {
    install();
    Files.writeString(site.resolve("solve-done"), "");
    Files.writeString(site.resolve("solve-record-fields"), "");
    Files.writeString(
        site.resolve("bay/track.ae"),
        """
        transport track {
          segments = [{ length = 3 }, { length = 5 smooth = 7 }]
        }
        """);
    var out = new ByteArrayOutputStream();
    var err = new ByteArrayOutputStream();

    int status =
        Ae.run(
            List.of(
                "--json",
                "solve",
                "--assembly",
                "bay",
                "track",
                "--component",
                "fixture.transport",
                "--solver",
                "route"),
            site,
            new PrintStream(out),
            new PrintStream(err));

    String output = out.toString(StandardCharsets.UTF_8);
    assertEquals(0, status, output + err.toString(StandardCharsets.UTF_8));
    assertTrue(output.contains("\"outcome\":\"done\""), output);
    assertTrue(output.contains("\"summary\":\"false:3,true:7\""), output);
  }

  @Test
  void packagedCommandRunsRegisteredSolverAndReleasesOwnership() throws Exception {
    SourceLauncher.assumeRunnable();
    install();
    Files.writeString(site.resolve("solve-done"), "");
    Path engine = Path.of("..").toAbsolutePath().normalize();
    String modules =
        List.of(
                "cli",
                "authoring",
                "authoring-api",
                "lsp",
                "serve",
                "workspace",
                "engine",
                "canonical-json",
                "extension-api",
                "logging",
                "sync-protocol",
                "world")
            .stream()
            .map(name -> engine.resolve(name + "/build/libs/" + name + ".jar").toString())
            .collect(Collectors.joining(File.pathSeparator));
    modules += File.pathSeparator + engine.resolve("cli/build/library-jars");
    var process =
        new ProcessBuilder(
                engine.resolveSibling("bin").resolve("ae-java").toString(),
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                modules,
                "--json",
                "solve",
                "bay.track",
                "--component",
                "fixture.transport",
                "--solver",
                "route")
            .directory(site.toFile())
            .start();
    assertTrue(process.waitFor(30, TimeUnit.SECONDS));
    String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    String errors = new String(process.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
    assertEquals(0, process.exitValue(), errors);
    assertEquals("", errors);
    var lines = output.lines().toList();
    assertEquals(2, lines.size());
    assertTrue(lines.getFirst().contains("\"event\":\"started\""));
    assertTrue(lines.getLast().contains("\"event\":\"finished\""));
    assertTrue(output.endsWith("\n"));
    for (String line : lines) {
      var parsed = CanonicalJson.read(line.getBytes(StandardCharsets.UTF_8));
      var value = ((ReadResult.Accepted) parsed).value();
      assertEquals(line, new String(CanonicalJson.write(value), StandardCharsets.UTF_8));
    }
    Path jobs = site.resolve(".ae-world/jobs");
    Path ownership = jobs.resolve("serve-1");
    String id = Files.readString(ownership).trim();
    assertTrue(Files.exists(jobs.resolve(id).resolve("solution")));
    String retained = Files.readString(jobs.resolve(id).resolve("result.json"));
    var finished =
        (JsonObject)
            ((ReadResult.Accepted)
                    CanonicalJson.read(lines.getLast().getBytes(StandardCharsets.UTF_8)))
                .value();
    var result = (JsonObject) finished.members().get("result");
    assertEquals(
        java.util.Set.of("job", "outcome", "files", "report", "edit", "refused"),
        result.members().keySet());
    assertEquals(new String(CanonicalJson.write(result), StandardCharsets.UTF_8) + "\n", retained);
    try (var channel =
            java.nio.channels.FileChannel.open(ownership, java.nio.file.StandardOpenOption.WRITE);
        var lock = channel.tryLock()) {
      assertTrue(lock != null);
    }
  }

  @Test
  void unknownSolverDoesNotAllocateAJob() throws Exception {
    install();
    Files.writeString(site.resolve("solve-observe"), "");
    var out = new ByteArrayOutputStream();
    var err = new ByteArrayOutputStream();
    int status =
        Ae.run(
            List.of(
                "--json",
                "solve",
                "bay.missing",
                "--component",
                "fixture.transport",
                "--solver",
                "missing"),
            site,
            new PrintStream(out),
            new PrintStream(err));

    assertEquals(1, status, err.toString(StandardCharsets.UTF_8));
    assertTrue(out.toString(StandardCharsets.UTF_8).contains("\"cause\":\"unknown_solver\""));
    assertTrue(Files.notExists(site.resolve(".ae-world/jobs")));
    assertTrue(Files.notExists(site.resolve("solve-called")));
  }

  @Test
  void targetAndKindRefusalsDoNotAllocateOrCallTheSolver() throws Exception {
    install();
    Files.writeString(site.resolve("solve-observe"), "");
    useBothComponents();
    Files.writeString(site.resolve("bay/bank.ae"), "bank embankment { width = 1 }\n");
    var out = new ByteArrayOutputStream();
    var err = new ByteArrayOutputStream();
    for (String element : List.of("missing", "embankment")) {
      out.reset();
      int status =
          Ae.run(
              List.of(
                  "--json",
                  "solve",
                  "bay." + element,
                  "--component",
                  "fixture.transport",
                  "--solver",
                  "route"),
              site,
              new PrintStream(out),
              new PrintStream(err));
      assertEquals(1, status, err.toString(StandardCharsets.UTF_8));
      String cause = element.equals("missing") ? "unknown_element" : "wrong_kind";
      assertTrue(out.toString(StandardCharsets.UTF_8).contains("\"cause\":\"" + cause + "\""));
      assertTrue(Files.notExists(site.resolve(".ae-world/jobs")));
      assertTrue(Files.notExists(site.resolve("solve-called")));
    }
  }

  @Test
  void lockedLibraryIsRefusedAfterKindWithoutStartingTheSolver() throws Exception {
    install();
    Files.writeString(site.resolve("solve-observe"), "");
    useBothComponents();
    byte[] declaration =
        "{\"uses\":[\"fixture.earthworks\",\"fixture.transport\"]}\n"
            .getBytes(StandardCharsets.UTF_8);
    byte[] track = "transport track {}\n".getBytes(StandardCharsets.UTF_8);
    byte[] bank = "bank embankment { width = 1 }\n".getBytes(StandardCharsets.UTF_8);
    var digest =
        Fingerprint.of(
            new JsonArray(
                List.of(
                    new JsonArray(
                        List.of(
                            new JsonString("bank.ae"),
                            new JsonString(Fingerprint.of(bank).text()))),
                    new JsonArray(
                        List.of(
                            new JsonString("library.json"),
                            new JsonString(Fingerprint.of(declaration).text()))),
                    new JsonArray(
                        List.of(
                            new JsonString("track.ae"),
                            new JsonString(Fingerprint.of(track).text()))))));
    Path library = site.resolve(".ae-world/libraries").resolve(digest.digits());
    Files.createDirectories(library);
    Files.write(library.resolve("library.json"), declaration);
    Files.write(library.resolve("track.ae"), track);
    Files.write(library.resolve("bank.ae"), bank);
    Files.delete(site.resolve("bay/track.ae"));
    String lock = Files.readString(site.resolve("world.lock"));
    Files.writeString(
        site.resolve("world.lock"),
        lock.replace(
            "\"libraries\":{}", "\"libraries\":{\"fixture.halls\":\"" + digest.text() + "\"}"));
    var out = new ByteArrayOutputStream();
    var err = new ByteArrayOutputStream();
    for (String element : List.of("track", "embankment")) {
      out.reset();
      int status =
          Ae.run(
              List.of(
                  "--json",
                  "solve",
                  "bay." + element,
                  "--component",
                  "fixture.transport",
                  "--solver",
                  "route"),
              site,
              new PrintStream(out),
              new PrintStream(err));
      assertEquals(1, status, err.toString(StandardCharsets.UTF_8));
      String cause = element.equals("track") ? "locked_library" : "wrong_kind";
      String output = out.toString(StandardCharsets.UTF_8);
      assertTrue(output.contains("\"cause\":\"" + cause + "\""), output);
      assertTrue(Files.notExists(site.resolve(".ae-world/jobs")));
      assertTrue(Files.notExists(site.resolve("solve-called")));
    }
  }

  @Test
  void blockingCompileAndUnknownSelectorRefuseBeforeJobAllocation() throws Exception {
    install();
    Files.writeString(site.resolve("bay/track.ae"), "transport track {\n");
    var out = new ByteArrayOutputStream();
    var err = new ByteArrayOutputStream();
    var args =
        List.of(
            "--json",
            "solve",
            "bay.track",
            "--component",
            "fixture.transport",
            "--solver",
            "route");
    assertEquals(1, Ae.run(args, site, new PrintStream(out), new PrintStream(err)));
    assertTrue(out.toString(StandardCharsets.UTF_8).contains("\"event\":\"refused\""));
    assertTrue(Files.notExists(site.resolve(".ae-world/jobs")));

    Files.writeString(site.resolve("bay/track.ae"), "transport track {}\n");
    out.reset();
    var selected = new java.util.ArrayList<>(args);
    selected.addAll(List.of("--snapshot", "sha256:ab"));
    assertEquals(1, Ae.run(selected, site, new PrintStream(out), new PrintStream(err)));
    assertTrue(out.toString(StandardCharsets.UTF_8).contains("\"event\":\"refused\""));
    assertTrue(Files.notExists(site.resolve(".ae-world/jobs")));
  }

  @Test
  void stoppedSolverRetainsItsReportWithoutSolution() throws Exception {
    install();
    Files.writeString(site.resolve("solve-extra-files"), "");
    var out = new ByteArrayOutputStream();
    var err = new ByteArrayOutputStream();
    int status =
        Ae.run(
            List.of(
                "--json",
                "solve",
                "bay.track",
                "--component",
                "fixture.transport",
                "--solver",
                "route"),
            site,
            new PrintStream(out),
            new PrintStream(err));

    assertEquals(1, status, err.toString(StandardCharsets.UTF_8));
    String output = out.toString(StandardCharsets.UTF_8);
    assertTrue(output.contains("\"cause\":\"stopped\""));
    assertTrue(output.contains("\"summary\":\"track:9\""));
    Path jobs = site.resolve(".ae-world/jobs");
    String id = Files.readString(jobs.resolve("serve-1")).trim();
    String retained = Files.readString(jobs.resolve(id).resolve("result.json"));
    assertTrue(
        retained.contains(
            "\"files\":[\".ae-world/jobs/" + id + "/a\",\".ae-world/jobs/" + id + "/nested/z\"]"));
    assertTrue(Files.notExists(jobs.resolve(id).resolve("solution")));
  }

  @Test
  void absentSnapshotGivesTheSolverAnUnknownWorld() throws Exception {
    install();
    Files.writeString(site.resolve("solve-world"), "");
    var out = new ByteArrayOutputStream();
    var err = new ByteArrayOutputStream();
    int status =
        Ae.run(
            List.of(
                "--json",
                "solve",
                "bay.track",
                "--component",
                "fixture.transport",
                "--solver",
                "route"),
            site,
            new PrintStream(out),
            new PrintStream(err));

    assertEquals(1, status, err.toString(StandardCharsets.UTF_8));
    assertTrue(
        out.toString(StandardCharsets.UTF_8).contains("\"summary\":\"Unknown cell at 0,0,0\""));
  }

  @Test
  void snapshotSelectorDistinguishesUniqueAndAmbiguousMatches() throws Exception {
    install();
    Files.writeString(site.resolve("solve-world"), "");
    Files.writeString(site.resolve("solve-observe"), "");
    Path snapshots = site.resolve(".ae-world/snapshots");
    Files.createDirectories(snapshots);
    String first = "bda553f67f242b910b86c6b2b82363ecbf609b26942769601719cf945125a3a7.json";
    String second = "be21214ec88dd5ea67af5ec4593ff599ea215a16c3bd9b78735ed98dab36beb2.json";
    Files.copy(
        Path.of(
            System.getProperty("assembly.fixtureRoot"),
            "plan-directory",
            "one-box",
            ".ae",
            "snapshots",
            first),
        snapshots.resolve(first));
    Files.copy(
        Path.of(
            System.getProperty("assembly.fixtureRoot"),
            "renders",
            "inputs",
            "biomes",
            ".ae",
            "snapshots",
            second),
        snapshots.resolve(second));
    String registry = "0fd2c7aea8b8fe911e218e2fc73dfbda98a8421aa3bb9d315ae9e4d4804c40e0.json";
    Path registries = site.resolve(".ae-world/registry");
    Files.createDirectories(registries);
    Files.copy(
        Path.of(
            System.getProperty("assembly.fixtureRoot"),
            "plan-directory",
            "one-box",
            ".ae",
            "registry",
            registry),
        registries.resolve(registry));
    var out = new ByteArrayOutputStream();
    var err = new ByteArrayOutputStream();
    var base =
        List.of(
            "--json",
            "solve",
            "bay.track",
            "--component",
            "fixture.transport",
            "--solver",
            "route",
            "--snapshot");
    var ambiguous = new java.util.ArrayList<>(base);
    ambiguous.add("b");
    assertEquals(1, Ae.run(ambiguous, site, new PrintStream(out), new PrintStream(err)));
    assertTrue(out.toString(StandardCharsets.UTF_8).contains("ambiguous"));
    assertTrue(Files.notExists(site.resolve(".ae-world/jobs")));

    out.reset();
    var incomplete = new java.util.ArrayList<>(base);
    incomplete.set(incomplete.indexOf("route"), "missing");
    incomplete.add("bda5");
    Files.writeString(site.resolve("bay/track.ae"), "transport track {\n");
    assertEquals(1, Ae.run(incomplete, site, new PrintStream(out), new PrintStream(err)));
    assertTrue(out.toString(StandardCharsets.UTF_8).contains("AE1001"));
    assertTrue(Files.notExists(site.resolve(".ae-world/jobs")));
    assertTrue(Files.notExists(site.resolve("solve-called")));

    Files.writeString(site.resolve("bay/track.ae"), "transport track {}\n");
    out.reset();
    assertEquals(1, Ae.run(incomplete, site, new PrintStream(out), new PrintStream(err)));
    assertTrue(out.toString(StandardCharsets.UTF_8).contains("\"cause\":\"incomplete_capture\""));
    assertTrue(Files.notExists(site.resolve(".ae-world/jobs")));
    assertTrue(Files.notExists(site.resolve("solve-called")));

    out.reset();
    var unique = new java.util.ArrayList<>(base);
    unique.add("bda5");
    unique.addAll(List.of("--registry", "0fd2"));
    assertEquals(1, Ae.run(unique, site, new PrintStream(out), new PrintStream(err)));
    String output = out.toString(StandardCharsets.UTF_8);
    assertTrue(output.contains("\"summary\":\"minecraft:chest\""), output);
  }

  @Test
  void standaloneOffersAClosedDocumentWithoutPublishingItsFile() throws Exception {
    install();
    Files.writeString(site.resolve("solve-done"), "");
    String design = Files.readString(site.resolve("bay/track.ae"));
    var out = new ByteArrayOutputStream();
    var err = new ByteArrayOutputStream();
    int status =
        Ae.run(
            List.of(
                "--json",
                "solve",
                "bay.track",
                "--component",
                "fixture.transport",
                "--solver",
                "route"),
            site,
            new PrintStream(out),
            new PrintStream(err));

    assertEquals(0, status, err.toString(StandardCharsets.UTF_8));
    String result = out.toString(StandardCharsets.UTF_8);
    assertTrue(result.contains("\"kind\":\"solvedFile\""), result);
    assertTrue(result.contains("\"version\":null"), result);
    var event =
        (JsonObject)
            ((ReadResult.Accepted)
                    CanonicalJson.read(
                        result.lines().toList().getLast().getBytes(StandardCharsets.UTF_8)))
                .value();
    var offer = (JsonObject) event.members().get("result");
    assertWorldOffer(site.toRealPath(), offer);
    assertEquals(design, Files.readString(site.resolve("bay/track.ae")));
    assertTrue(Files.notExists(site.resolve("bay/data")));
  }

  /// The same publication order and complete binding apply to served and standalone jobs.
  static void assertWorldOffer(Path root, JsonObject offer) throws IOException {
    assertWorldOffer(root, offer, "track");
  }

  static void assertWorldOffer(Path root, JsonObject offer, String element) throws IOException {
    var edit = (JsonObject) offer.members().get("edit");
    var changes = ((JsonArray) edit.members().get("documentChanges")).elements();
    var solved = (JsonObject) changes.getFirst();
    var bindings = (JsonObject) changes.get(changes.size() - 2);
    var guard = (JsonObject) changes.getLast();
    String id = ((JsonString) offer.members().get("job")).value();
    Path directory = root.resolve(".ae-world/jobs").resolve(id);
    Path staged = directory.resolve("bindings.json");
    Path destination = root.resolve(".ae-world/bindings/bay.json");
    String file = Fingerprint.of(Files.readAllBytes(directory.resolve("solution"))).text();
    byte[] table = Files.readAllBytes(staged);
    assertEquals(
        "{\"data/solved/"
            + element
            + ".answer\":{\"bindings\":[[\"bay."
            + element
            + "\",\"answer\"]],\"file\":\""
            + file
            + "\"}}",
        new String(table, StandardCharsets.UTF_8));
    assertEquals(new JsonString("solvedFile"), solved.members().get("kind"));
    assertEquals(
        new JsonString(root.resolve("bay/data/solved/" + element + ".answer").toUri().toString()),
        solved.members().get("newUri"));
    assertEquals(
        new JsonString(root.resolve("bay/track.ae").toUri().toString()),
        solved.members().get("designUri"));
    assertEquals(new JsonString(file), solved.members().get("solutionFingerprint"));
    assertEquals(5, bindings.members().size());
    assertEquals(new JsonString("solutionBindings"), bindings.members().get("kind"));
    assertEquals(new JsonString(staged.toUri().toString()), bindings.members().get("oldUri"));
    assertEquals(new JsonString(destination.toUri().toString()), bindings.members().get("newUri"));
    assertEquals(JsonNull.NULL, bindings.members().get("previousFingerprint"));
    assertEquals(
        new JsonString(Fingerprint.of(table).text()), bindings.members().get("fingerprint"));
    assertEquals(new JsonString("solveGuard"), guard.members().get("kind"));
    assertTrue(Files.notExists(destination));
  }

  @Test
  void refusesAnInvalidWorldBeforeContactingTheSolver() throws Exception {
    install();
    Files.writeString(site.resolve("solve-observe"), "");
    Files.writeString(
        site.resolve(".ae-world/format.json"),
        "{\"features\":[],\"format\":2,\"world\":\"different\"}");
    var out = new ByteArrayOutputStream();
    var err = new ByteArrayOutputStream();
    assertEquals(
        1,
        Ae.run(
            List.of("solve", "bay.track", "--component", "fixture.transport", "--solver", "route"),
            site,
            new PrintStream(out),
            new PrintStream(err)));
    assertTrue(
        err.toString(StandardCharsets.UTF_8).contains(".ae-world/format.json"), err::toString);
    assertTrue(Files.notExists(site.resolve(".ae-world/jobs")));
    assertTrue(Files.notExists(site.resolve("solve-called")));
  }

  @Test
  void solverFailureRetainsItsReportWithoutSolution() throws Exception {
    install();
    Files.writeString(site.resolve("solve-fail"), "");
    Files.writeString(site.resolve("solve-extra-files"), "");
    var out = new ByteArrayOutputStream();
    var err = new ByteArrayOutputStream();
    int status =
        Ae.run(
            List.of(
                "--json",
                "solve",
                "bay.track",
                "--component",
                "fixture.transport",
                "--solver",
                "route"),
            site,
            new PrintStream(out),
            new PrintStream(err));

    assertEquals(1, status, err.toString(StandardCharsets.UTF_8));
    assertTrue(out.toString(StandardCharsets.UTF_8).contains("\"cause\":\"solver_failed\""));
    assertTrue(out.toString(StandardCharsets.UTF_8).contains("fixture failure"));
    Path jobs = site.resolve(".ae-world/jobs");
    String id = Files.readString(jobs.resolve("serve-1")).trim();
    String retained = Files.readString(jobs.resolve(id).resolve("result.json"));
    assertTrue(
        retained.contains(
            "\"files\":[\".ae-world/jobs/" + id + "/a\",\".ae-world/jobs/" + id + "/nested/z\"]"));
    assertTrue(Files.notExists(jobs.resolve(id).resolve("solution")));
  }

  @Test
  void workerExitClassifiesFaultAndIoAndRemovesTheJob() throws Exception {
    install();
    for (var outcome : List.of("io", "fault")) {
      Path marker = Files.writeString(site.resolve("solve-worker-" + outcome), "");
      var out = new ByteArrayOutputStream();
      var err = new ByteArrayOutputStream();
      int status =
          Ae.run(
              List.of(
                  "--json",
                  "solve",
                  "bay.track",
                  "--component",
                  "fixture.transport",
                  "--solver",
                  "route"),
              site,
              new PrintStream(out),
              new PrintStream(err));

      assertEquals(outcome.equals("io") ? 4 : 3, status, err.toString(StandardCharsets.UTF_8));
      assertTrue(out.toString(StandardCharsets.UTF_8).contains("\"event\":\"failed\""));
      try (var jobs = Files.list(site.resolve(".ae-world/jobs"))) {
        assertEquals(0, jobs.count());
      }
      Files.delete(marker);
    }
  }

  @Test
  void aSolutionCollisionCannotOverwriteTheDesign() throws Exception {
    install();
    Files.writeString(site.resolve("solve-collide"), "");
    String original = Files.readString(site.resolve("bay/track.ae"));
    var out = new ByteArrayOutputStream();
    var err = new ByteArrayOutputStream();
    int status =
        Ae.run(
            List.of(
                "--json",
                "solve",
                "bay.track",
                "--component",
                "fixture.transport",
                "--solver",
                "route"),
            site,
            new PrintStream(out),
            new PrintStream(err));

    assertEquals(1, status, err.toString(StandardCharsets.UTF_8));
    assertTrue(
        out.toString(StandardCharsets.UTF_8).contains("cannot stage solution"), out::toString);
    assertEquals(original, Files.readString(site.resolve("bay/track.ae")));
    // The failed job is retained, and what the solver put in its way is not the job's to remove.
    Path jobs = site.resolve(".ae-world/jobs");
    String id = Files.readString(jobs.resolve("serve-1")).trim();
    assertTrue(Files.isSymbolicLink(jobs.resolve(id).resolve("solution")));
  }

  @Test
  void aResultCollisionCannotOverwriteTheDesign() throws Exception {
    install();
    Files.writeString(site.resolve("solve-result-collide"), "");
    String original = Files.readString(site.resolve("bay/track.ae"));
    var out = new ByteArrayOutputStream();
    var err = new ByteArrayOutputStream();
    int status =
        Ae.run(
            List.of(
                "--json",
                "solve",
                "bay.track",
                "--component",
                "fixture.transport",
                "--solver",
                "route"),
            site,
            new PrintStream(out),
            new PrintStream(err));

    assertEquals(4, status, err.toString(StandardCharsets.UTF_8));
    assertEquals(original, Files.readString(site.resolve("bay/track.ae")));
    try (var jobs = Files.list(site.resolve(".ae-world/jobs"))) {
      assertEquals(0, jobs.count());
    }
  }

  @Test
  void interruptionCancelsTheWorkerAndRemovesItsJob() throws Exception {
    install();
    Files.createFile(site.resolve("solve-cancel"));
    Path ready = site.resolve("solve-waiting");
    Path hold = Files.createFile(site.resolve("solve-cancel-hold"));
    Path cancelled = site.resolve("solve-cancelled");

    var out = new ByteArrayOutputStream();
    var err = new ByteArrayOutputStream();
    var status = new AtomicInteger(-1);
    var command =
        new Thread(() ->
            status.set(
                Ae.run(
                    List.of(
                        "--json",
                        "solve",
                        "bay.track",
                        "--component",
                        "fixture.transport",
                        "--solver",
                        "route"),
                    site,
                    new PrintStream(out),
                    new PrintStream(err))));

    ProcessHandle worker;
    command.start();
    try {
      try {
        awaitMarker(ready);
        long pid = Long.parseLong(Files.readString(ready, StandardCharsets.UTF_8));
        worker = ProcessHandle.of(pid).orElseThrow();
        assertTrue(Files.notExists(cancelled), "fixture acknowledged before interruption");
      } finally {
        command.interrupt();
      }

      awaitMarker(cancelled);
      assertTrue(worker.isAlive());
      try (var channel =
          FileChannel.open(site.resolve(".ae-world/jobs/serve-1"), StandardOpenOption.WRITE)) {
        org.junit.jupiter.api.Assertions.assertThrows(
            OverlappingFileLockException.class, channel::tryLock);
      }
    } finally {
      try {
        Files.delete(hold);
      } finally {
        command.join(WAIT_ATTEMPTS * POLL_MILLIS);
      }
    }

    assertTrue(!command.isAlive());
    assertEquals(1, status.get(), err.toString(StandardCharsets.UTF_8));
    String output = out.toString(StandardCharsets.UTF_8);
    assertTrue(output.contains("\"cause\":\"cancelled\""));
    assertTrue(!output.contains("\"event\":\"progress\""));
    assertEquals(1, output.lines().filter(line -> line.contains("\"event\":\"refused\"")).count());
    assertTrue(!output.contains("\"event\":\"finished\""));
    assertTrue(!output.contains("\"event\":\"failed\""));
    assertTrue(!worker.isAlive());
    assertEquals(0, Files.size(cancelled), "cancellation acknowledgement must not carry the PID");
    try (var jobs = Files.list(site.resolve(".ae-world/jobs"))) {
      assertEquals(0, jobs.count());
    }
  }

  /// Waits for the solver fixture to publish a signal.
  private static void awaitMarker(Path marker) throws InterruptedException {
    for (int attempt = 0; attempt < WAIT_ATTEMPTS && Files.notExists(marker); attempt++) {
      Thread.sleep(POLL_MILLIS);
    }
    assertTrue(
        Files.exists(marker), () -> "solver fixture did not publish " + marker.getFileName());
  }

  @Test
  void cancellationAfterTheChildClosesItsRequestPipeRemovesTheJob() throws Exception {
    install();
    Files.writeString(site.resolve("solve-close-input"), "");
    var out = new ByteArrayOutputStream();
    var err = new ByteArrayOutputStream();
    var status = new AtomicInteger(-1);
    var command =
        new Thread(() ->
            status.set(
                Ae.run(
                    List.of(
                        "--json",
                        "solve",
                        "bay.track",
                        "--component",
                        "fixture.transport",
                        "--solver",
                        "route"),
                    site,
                    new PrintStream(out),
                    new PrintStream(err))));
    command.start();
    try {
      for (int attempt = 0;
          attempt < WAIT_ATTEMPTS && Files.notExists(site.resolve("solve-input-closed"));
          attempt++) Thread.sleep(POLL_MILLIS);
      assertTrue(Files.exists(site.resolve("solve-input-closed")));
      command.interrupt();
    } finally {
      Files.delete(site.resolve("solve-close-input"));
      command.join(WAIT_ATTEMPTS * POLL_MILLIS);
    }
    assertTrue(!command.isAlive());
    assertEquals(1, status.get(), err.toString(StandardCharsets.UTF_8));
    String output = out.toString(StandardCharsets.UTF_8);
    assertTrue(output.contains("\"cause\":\"cancelled\""), output);
    assertEquals(1, output.lines().filter(line -> line.contains("\"event\":\"refused\"")).count());
    assertTrue(!output.contains("\"event\":\"finished\""));
    assertTrue(!output.contains("\"event\":\"failed\""));
    try (var jobs = Files.list(site.resolve(".ae-world/jobs"))) {
      assertEquals(0, jobs.count());
    }
  }

  @Test
  void repeatedInterruptionSendsOneCancelAndReapsBeforeRelease() throws Exception {
    install();
    Files.writeString(site.resolve("solve-cancel"), "");
    Files.writeString(site.resolve("solve-cancel-hold"), "");
    var child = new AtomicReference<ObservedProcess>();
    var command =
        new SolveCommand((directory, inputs) -> {
          var observed =
              new ObservedProcess(new ChildLauncher(directory, inputs).startStandalone());
          child.set(observed);
          return observed;
        });
    command.element = "bay.track";
    command.component = "fixture.transport";
    command.solver = "route";
    var out = new ByteArrayOutputStream();
    var err = new ByteArrayOutputStream();
    var events =
        new EventSink(
            Rendering.JSON,
            InputStream.nullInputStream(),
            new PrintStream(out),
            new PrintStream(err));
    var status = new AtomicReference<ExitCode>();
    var thread = new Thread(() -> status.set(command.run(site, events)));
    thread.start();
    try {
      for (int attempt = 0;
          attempt < WAIT_ATTEMPTS && Files.notExists(site.resolve("solve-waiting"));
          attempt++) Thread.sleep(POLL_MILLIS);
      assertTrue(Files.exists(site.resolve("solve-waiting")));
      thread.interrupt();
      for (int attempt = 0;
          attempt < WAIT_ATTEMPTS && Files.notExists(site.resolve("solve-cancelled"));
          attempt++) Thread.sleep(POLL_MILLIS);
      assertTrue(Files.exists(site.resolve("solve-cancelled")));
      for (int attempt = 0;
          attempt < WAIT_ATTEMPTS
              && thread.getState() != Thread.State.WAITING
              && thread.getState() != Thread.State.TIMED_WAITING;
          attempt++) Thread.sleep(POLL_MILLIS);
      assertTrue(
          thread.getState() == Thread.State.WAITING
              || thread.getState() == Thread.State.TIMED_WAITING);
      thread.interrupt();
      thread.join(INTERRUPT_OBSERVATION_MILLIS);
      assertTrue(thread.isAlive());
      assertTrue(child.get().isAlive());
      try (var channel =
          FileChannel.open(site.resolve(".ae-world/jobs/serve-1"), StandardOpenOption.WRITE)) {
        org.junit.jupiter.api.Assertions.assertThrows(
            OverlappingFileLockException.class, channel::tryLock);
      }
    } finally {
      Files.deleteIfExists(site.resolve("solve-cancel-hold"));
      thread.join(WAIT_ATTEMPTS * POLL_MILLIS);
    }
    assertTrue(!thread.isAlive());
    assertEquals(ExitCode.REFUSED, status.get());
    assertTrue(!child.get().isAlive());
    assertEquals(
        1, child.get().sent().lines().filter(line -> line.equals("{\"cancel\":null}")).count());
    String output = out.toString(StandardCharsets.UTF_8);
    assertEquals(1, output.lines().filter(line -> line.contains("\"event\":\"refused\"")).count());
    assertTrue(output.contains("\"cause\":\"cancelled\""), output);
    assertTrue(!output.contains("\"event\":\"finished\""));
    assertTrue(!output.contains("\"event\":\"failed\""));
    try (var jobs = Files.list(site.resolve(".ae-world/jobs"))) {
      assertEquals(0, jobs.count());
    }
  }

  /// A closed worker pipe does not hide a completed cancellation.
  @Test
  void cancellationSurvivesTheChildExitingBeforeThePipeWrite() throws Exception {
    install();
    Files.writeString(site.resolve("solve-ignore"), "");
    var child = new AtomicReference<ObservedProcess>();
    var command =
        new SolveCommand((directory, inputs) -> {
          var observed =
              new ObservedProcess(
                  new ChildLauncher(directory, inputs).startStandalone(),
                  process -> {
                    try {
                      Files.delete(site.resolve("solve-ignore"));
                      if (!process.waitFor(WAIT_ATTEMPTS * POLL_MILLIS, TimeUnit.MILLISECONDS))
                        throw new IllegalStateException("child did not exit");
                    } catch (IOException failure) {
                      throw new java.io.UncheckedIOException(failure);
                    } catch (InterruptedException failure) {
                      Thread.currentThread().interrupt();
                      throw new IllegalStateException(failure);
                    }
                  });
          child.set(observed);
          return observed;
        });
    command.element = "bay.track";
    command.component = "fixture.transport";
    command.solver = "route";
    var out = new ByteArrayOutputStream();
    var err = new ByteArrayOutputStream();
    var events =
        new EventSink(
            Rendering.JSON,
            InputStream.nullInputStream(),
            new PrintStream(out),
            new PrintStream(err));
    var status = new AtomicReference<ExitCode>();
    var thread = new Thread(() -> status.set(command.run(site, events)));
    thread.start();
    try {
      for (int attempt = 0;
          attempt < WAIT_ATTEMPTS && Files.notExists(site.resolve("solve-waiting"));
          attempt++) Thread.sleep(POLL_MILLIS);
      assertTrue(Files.exists(site.resolve("solve-waiting")));
      thread.interrupt();
      thread.join(WAIT_ATTEMPTS * POLL_MILLIS);
    } finally {
      Files.deleteIfExists(site.resolve("solve-ignore"));
    }
    assertTrue(!thread.isAlive());
    assertEquals(ExitCode.REFUSED, status.get());
    assertEquals(1, child.get().cancelWrites.get());
    assertTrue(child.get().pipeFailed.get());
    assertTrue(!child.get().isAlive());
    String output = out.toString(StandardCharsets.UTF_8);
    assertTrue(output.contains("\"cause\":\"cancelled\""), output);
    assertEquals(1, output.lines().filter(line -> line.contains("\"event\":\"refused\"")).count());
    assertTrue(!output.contains("\"event\":\"finished\""));
    assertTrue(!output.contains("\"event\":\"failed\""));
    try (var jobs = Files.list(site.resolve(".ae-world/jobs"))) {
      assertEquals(0, jobs.count());
    }
  }

  /// Records requests while preserving the real worker's process lifecycle.
  private static final class ObservedProcess extends Process {
    private final Process delegate;
    private final ByteArrayOutputStream sent = new ByteArrayOutputStream();
    private final AtomicInteger cancelWrites = new AtomicInteger();
    private final AtomicBoolean pipeFailed = new AtomicBoolean();
    private final AtomicBoolean cancelPending = new AtomicBoolean();
    private final OutputStream output;

    ObservedProcess(Process delegate) {
      this(delegate, _ -> {});
    }

    ObservedProcess(Process delegate, Consumer<Process> beforeCancel) {
      this.delegate = delegate;
      output =
          new FilterOutputStream(delegate.getOutputStream()) {
            @Override
            public void write(int value) throws IOException {
              out.write(value);
              sent.write(value);
            }

            @Override
            public void write(byte[] bytes, int offset, int length) throws IOException {
              String message = new String(bytes, offset, length, StandardCharsets.UTF_8);
              if (message.equals("{\"cancel\":null}")) {
                cancelWrites.incrementAndGet();
                cancelPending.set(true);
                beforeCancel.accept(delegate);
              }
              try {
                out.write(bytes, offset, length);
              } catch (IOException failure) {
                if (message.equals("{\"cancel\":null}")) pipeFailed.set(true);
                throw failure;
              }
              sent.write(bytes, offset, length);
            }

            @Override
            public void flush() throws IOException {
              try {
                out.flush();
              } catch (IOException failure) {
                if (cancelPending.get()) pipeFailed.set(true);
                throw failure;
              } finally {
                cancelPending.set(false);
              }
            }
          };
    }

    String sent() {
      return sent.toString(StandardCharsets.UTF_8);
    }

    @Override
    public OutputStream getOutputStream() {
      return output;
    }

    @Override
    public InputStream getInputStream() {
      return delegate.getInputStream();
    }

    @Override
    public InputStream getErrorStream() {
      return delegate.getErrorStream();
    }

    @Override
    public int waitFor() throws InterruptedException {
      return delegate.waitFor();
    }

    @Override
    public boolean waitFor(long timeout, TimeUnit unit) throws InterruptedException {
      return delegate.waitFor(timeout, unit);
    }

    @Override
    public int exitValue() {
      return delegate.exitValue();
    }

    @Override
    public void destroy() {
      delegate.destroy();
    }

    @Override
    public Process destroyForcibly() {
      delegate.destroyForcibly();
      return this;
    }

    @Override
    public boolean isAlive() {
      return delegate.isAlive();
    }

    @Override
    public long pid() {
      return delegate.pid();
    }

    @Override
    public ProcessHandle toHandle() {
      return delegate.toHandle();
    }

    @Override
    public CompletableFuture<Process> onExit() {
      return delegate.onExit().thenApply(_ -> this);
    }
  }

  @Test
  void laterSiteChangesDoNotReplaceCapturedInputs() throws Exception {
    install();
    Files.writeString(site.resolve("solve-ignore"), "");
    var out = new ByteArrayOutputStream();
    var err = new ByteArrayOutputStream();
    var status = new AtomicInteger(-1);
    var command =
        new Thread(() ->
            status.set(
                Ae.run(
                    List.of(
                        "--json",
                        "solve",
                        "bay.track",
                        "--component",
                        "fixture.transport",
                        "--solver",
                        "route"),
                    site,
                    new PrintStream(out),
                    new PrintStream(err))));
    command.start();
    for (int attempt = 0;
        attempt < WAIT_ATTEMPTS && Files.notExists(site.resolve("solve-waiting"));
        attempt++) Thread.sleep(POLL_MILLIS);
    assertTrue(Files.exists(site.resolve("solve-waiting")));
    Files.writeString(site.resolve("world.ae"), "invalid changed world");
    Files.delete(site.resolve("solve-ignore"));
    command.join(WAIT_ATTEMPTS * POLL_MILLIS);

    assertTrue(!command.isAlive());
    assertEquals(1, status.get(), err.toString(StandardCharsets.UTF_8));
    assertTrue(out.toString(StandardCharsets.UTF_8).contains("\"summary\":\"track:9\""));
    assertEquals("invalid changed world", Files.readString(site.resolve("world.ae")));
  }

  @Test
  void unresponsiveCancellationEndsTheWorkerAndRemovesItsJob() throws Exception {
    install();
    Files.writeString(site.resolve("solve-ignore"), "");
    var out = new ByteArrayOutputStream();
    var err = new ByteArrayOutputStream();
    var status = new AtomicInteger(-1);
    var command =
        new Thread(() ->
            status.set(
                Ae.run(
                    List.of(
                        "--json",
                        "solve",
                        "bay.track",
                        "--component",
                        "fixture.transport",
                        "--solver",
                        "route"),
                    site,
                    new PrintStream(out),
                    new PrintStream(err))));
    command.start();
    for (int attempt = 0;
        attempt < WAIT_ATTEMPTS && Files.notExists(site.resolve("solve-waiting"));
        attempt++) Thread.sleep(POLL_MILLIS);
    assertTrue(Files.exists(site.resolve("solve-waiting")));
    long started = System.nanoTime();
    command.interrupt();
    Thread.sleep(SECOND_INTERRUPT_MILLIS);
    command.interrupt();
    command.join(WAIT_ATTEMPTS * POLL_MILLIS);
    long elapsed = TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - started);

    assertTrue(!command.isAlive());
    assertTrue(
        elapsed >= MIN_CANCEL_SECONDS && elapsed < MAX_CANCEL_SECONDS,
        "elapsed seconds: " + elapsed);
    assertEquals(3, status.get(), err.toString(StandardCharsets.UTF_8));
    assertTrue(out.toString(StandardCharsets.UTF_8).contains("\"invariant\":\"cancel_timeout\""));
    try (var jobs = Files.list(site.resolve(".ae-world/jobs"))) {
      assertEquals(0, jobs.count());
    }
  }

  /// Installs a complete world and its real registered authoring fixture.
  private void install() throws Exception {
    TransportJobSite.installWorld(site, WorkerListFixtures.Variant.SOLVE, "transport track {}\n");
  }

  private void useBothComponents() throws IOException {
    Files.writeString(
        site.resolve("world.ae"),
        "world hall { format = 2 language = 1 uses = [\"fixture.transport\", \"fixture.earthworks\"] }");
  }
}
