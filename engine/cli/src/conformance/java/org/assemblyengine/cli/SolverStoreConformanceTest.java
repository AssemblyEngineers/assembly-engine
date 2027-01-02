package org.assemblyengine.cli;

import static org.assemblyengine.cli.PrivateStoreScenario.object;
import static org.assemblyengine.cli.PrivateStoreScenario.strings;
import static org.assemblyengine.cli.PrivateStoreScenario.text;
import static org.assemblyengine.cli.PrivateStoreSite.json;
import static org.assemblyengine.engine.language.TestSites.reservedBytes;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.StoreFile;
import org.assemblyengine.authoring.api.StoreName;
import org.assemblyengine.build.fixtures.CanonicalOffer;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.serve.JobLedger;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/// Runs private-store golden cases against the authoring API, standalone solver, serve worker and
/// planner.
class SolverStoreConformanceTest {
  private static final int SUCCESS = 0;
  private static final int REFUSED = 1;
  private static final int TIMEOUT_SECONDS = 30;
  private static final int MAX_FILES = 1024;
  private static final int MAX_FILE_BYTES = 67_108_864;
  private static final int MAX_NAME_BYTES = 128;
  private static final int SHA256_BYTES = 32;
  private static final String GOLDEN_ENVELOPE =
      "sha256:9afc408401c0f37f8ae436cafe369140fa88ba5e955b684f000655fc961f0671";
  private static final String GOLDEN_DESIGN =
      "sha256:64d2aca5445e159d7b16ea6ceec89339eab1d3855036e66a24d5c5e0c6a3715a";
  private static final String INVALID_STORE =
      "java.lang.IllegalArgumentException: invalid solver store";
  private static final List<String> SOLVE =
      List.of(
          "--json",
          "solve",
          "--assembly",
          "bay",
          "rail",
          "--component",
          PrivateStoreSite.COMPONENT,
          "--solver",
          "route");
  private static final List<String> WORLD_SOLVE = withWorld(SOLVE);
  private static final List<String> PLAN =
      withWorld(List.of("--json", "plan", "--assembly", "bay"));

  @TempDir Path temporary;

  @TestFactory
  Stream<DynamicTest> goldenCases() throws IOException {
    return PrivateStoreScenario.read().stream()
        .map(row -> dynamicTest(row.id(), () -> execute(row)));
  }

  /// Each golden row runs its concrete part of the Engine instead of replaying fixture outcomes.
  private void execute(PrivateStoreScenario row) throws Exception {
    switch (row) {
      case PrivateStoreScenario.Api api -> authoringSurface(api);
      case PrivateStoreScenario.Job job -> {
        var site = worldSite(job.id());
        site.prepare(job);
        standalone(site, job, SOLVE);
      }
      case PrivateStoreScenario.Validation validation -> validateFiles(validation);
      case PrivateStoreScenario.Planner planner -> planningIsUnchanged(planner);
      case PrivateStoreScenario.StoreRefusal refusal -> refusedStore(refusal);
      case PrivateStoreScenario.Raw raw -> storeCannotSupplyMember(raw);
    }
  }

  /// Both front ends must report the same offending directory before allocating a job.
  private void refusedStore(PrivateStoreScenario.StoreRefusal row) throws Exception {
    var world = worldSite(row.id());
    Path directory = Files.createDirectories(world.assembly().resolve(row.directory()));
    assertRefusedStandalone(world, row);
    Files.createSymbolicLink(directory.resolve("ground.bin"), directory.resolve("absent"));
    if (row.directory().startsWith(".ae/"))
      Files.createDirectories(world.store().resolve("renamed"));
    assertWorldLinkRefusal(world, directory.resolve("ground.bin"));
    if (row.directory().startsWith(".ae/")) {
      Files.delete(directory.resolve("ground.bin"));
      Files.delete(directory);
      Files.createFile(directory);
      assertRefusedStandalone(world, row);
    }
    var site = site(row.id() + "-worker");
    var original = Files.createDirectories(site.root().resolve(row.directory()));
    Files.createSymbolicLink(original.resolve("ground.bin"), original.resolve("absent"));
    try (var ledger = JobLedger.open(site.root());
        var worker = new PrivateStoreWorker(site, ledger)) {
      worker.start();
      worker.awaitIdle();
      var error = worker.startError();
      assertEquals(new JsonInteger(-32803), error.members().get("code"));
      assertEquals(row.finding().members().get("message"), error.members().get("message"));
      assertEquals(
          row.finding().members().get("code"), object(error, "data").members().get("code"));
      assertFalse(Files.exists(site.jobs().resolve(worker.job())));
    }
  }

  /// A reserved boundary that appears after binding is a start refusal, not a failed job.
  @Test
  void startRefusesAMisspelledStoreAddedAfterBinding() throws Exception {
    var site = site("misspelled-store-after-binding");
    try (var ledger = JobLedger.open(site.root());
        var worker = new PrivateStoreWorker(site, ledger)) {
      Files.createDirectories(site.root().resolve("data/Stores"));

      worker.start();
      worker.awaitIdle();

      var expected =
          json(
              """
              {
                "code": -32803,
                "message": "Reserved path spelling is invalid: data/Stores must be spelled data/stores.",
                "data": {"code": "AE2343"}
              }
              """);
      assertEquals(expected, worker.startError());
      assertFalse(Files.exists(site.jobs().resolve(worker.job())));
    }
  }

  private static void assertRefusedStandalone(
      PrivateStoreSite site, PrivateStoreScenario.StoreRefusal row) throws IOException {
    var event = terminal(CaseFiles.run(SOLVE, site.root()), REFUSED);
    assertEquals(List.of(row.finding()), PrivateStoreScenario.values(event, "findings"));
    assertEquals(JsonNull.NULL, event.members().get("result"));
    if (Files.exists(site.jobs())) assertJobsRemoved(site);
  }

  @Test
  @DisabledOnOs(
      value = OS.WINDOWS,
      disabledReason = "The test makes the store unreadable with Unix file permissions.")
  void unreadableStoreFailsTheJobWithoutStoppingTheWorker() throws Exception {
    var site = site("unreadable-store");
    var world = worldSite("unreadable-world");
    world.prepare(goldenJob("read-only-empty-store"));
    Files.createDirectories(world.store());
    site.prepare(goldenJob("read-only-empty-store"));
    Files.createDirectories(site.store());
    var permissions = Files.getPosixFilePermissions(site.store());
    try (var ledger = JobLedger.open(site.root());
        var worker = new PrivateStoreWorker(site, ledger)) {
      Files.setPosixFilePermissions(site.store(), java.util.Set.of());
      Files.setPosixFilePermissions(world.store(), java.util.Set.of());
      try {
        var run = CaseFiles.run(SOLVE, world.root());
        assertEquals(ExitCode.IO.status(), run.status(), run::printed);
        assertEquals("", run.err());
        var fault = object(json(run.out()), "fault");
        assertEquals("io", text(fault, "kind"));
        assertEquals(world.store().toString(), text(fault, "message"));
        assertTrue(Files.notExists(world.jobs()));
        assertTrue(Files.notExists(world.controls().resolve("entered")));

        worker.start();
        worker.awaitEnd();
        worker.request(PrivateStoreWorker.RESULT, "result");
        assertEquals("failed", text(worker.response(PrivateStoreWorker.RESULT), "outcome"));
        worker.request(PrivateStoreWorker.DISCARD, "discard");
        worker.assertAcknowledged(PrivateStoreWorker.DISCARD);
      } finally {
        Files.setPosixFilePermissions(site.store(), permissions);
        Files.setPosixFilePermissions(world.store(), permissions);
      }
    }
  }

  private void storeCannotSupplyMember(PrivateStoreScenario.Raw row) throws Exception {
    var site = worldSite(row.id());
    Path file = site.assembly().resolve("data").resolve(row.path());
    Files.createDirectories(file.getParent());
    Files.writeString(file, "private", StandardCharsets.UTF_8);
    Files.writeString(
        site.assembly().resolve("track.ae"),
        "transport rail { raw = \"" + row.path() + "\" }\n",
        StandardCharsets.UTF_8);

    var event = terminal(CaseFiles.run(SOLVE, site.root()), REFUSED);
    assertEquals(List.of(row.code()), stringsOfFindings(event));
    var finding =
        assertInstanceOf(
            JsonObject.class, PrivateStoreScenario.values(event, "findings").getFirst());
    assertEquals(row.cause(), text(finding, "cause"));
    assertEquals(row.path(), text(finding, "name"));
  }

  /// Checks the solver's private store surface and independent immutable values.
  private void authoringSurface(PrivateStoreScenario.Api api) throws Exception {
    assertEquals(PrivateStoreSite.API_LEVEL, api.level());
    assertEquals(List.of("storeNames", "storeFile"), api.methods());
    assertEquals(
        List.class, Problem.class.getDeclaredMethod(api.methods().getFirst()).getReturnType());
    assertEquals(
        Optional.class,
        Problem.class.getDeclaredMethod(api.methods().getLast(), StoreName.class).getReturnType());
    assertEquals(api.record(), StoreFile.class.getSimpleName());
    var components =
        Arrays.stream(StoreFile.class.getRecordComponents())
            .map(component -> component.getName())
            .toList();
    assertEquals(List.of("name", "data"), components);
    assertEquals("empty list", api.compatibility());

    assertEquals(
        List.of(),
        new Solution(new Name("answer"), ByteBuffer.allocate(0), "", List.of()).storeFiles());
    assertDefensiveCopies();

    // All job rows load a real part that declares this authoring API level. This row also loads it
    // directly in a standalone job, so an old level cannot pass when this case runs on its own.
    var sample = goldenJob("read-only-empty-store");
    var site =
        PrivateStoreSite.world(Files.createDirectory(temporary.resolve(api.id())), api.level());
    site.prepare(sample);
    standalone(site, sample, SOLVE);
  }

  /// A store value must copy only the source's remaining bytes and own its returned list.
  private static void assertDefensiveCopies() {
    final int start = 1;
    final int end = 3;
    byte[] bytes = {0, 1, 2, 3};
    var source = ByteBuffer.wrap(bytes).position(start).limit(end);
    var file = new StoreFile(StoreName.parse("a".repeat(MAX_NAME_BYTES)), source);
    assertEquals(start, source.position());
    assertEquals(end, source.limit());
    bytes[start] = 9;

    var first = file.data();
    var second = file.data();
    assertTrue(first.isReadOnly());
    assertEquals(ByteBuffer.wrap(new byte[] {1, 2}), first);
    first.get();
    assertEquals(ByteBuffer.wrap(new byte[] {1, 2}), second);
    assertThrows(
        IllegalArgumentException.class, () -> StoreName.parse("a".repeat(MAX_NAME_BYTES + 1)));
    assertThrows(NullPointerException.class, () -> new StoreFile(null, source));
    assertThrows(NullPointerException.class, () -> new StoreFile(StoreName.parse("valid"), null));

    var mutable = new ArrayList<>(List.of(file));
    var solution = solution(mutable);
    mutable.clear();
    assertEquals(List.of(file), solution.storeFiles());
    assertThrows(UnsupportedOperationException.class, () -> solution.storeFiles().clear());
    assertThrows(NullPointerException.class, () -> solution(null));
    var withMissingFile = Arrays.asList(new StoreFile[2]);
    withMissingFile.set(0, file);
    assertThrows(NullPointerException.class, () -> solution(withMissingFile));
  }

  private static Solution solution(List<StoreFile> files) {
    return new Solution(new Name("answer"), ByteBuffer.allocate(0), "", List.of(), files);
  }

  /// Exercises file names and precisely sized buffers at the API boundary.
  private static void validateFiles(PrivateStoreScenario.Validation validation) {
    if (validation.valid()) {
      assertEquals(validation.files().size(), solution(sizedFiles(validation)).storeFiles().size());
    } else {
      assertThrows(IllegalArgumentException.class, () -> solution(sizedFiles(validation)));
    }
  }

  /// Reuses the input storage so the four large companions only require one extra source buffer.
  private static List<StoreFile> sizedFiles(PrivateStoreScenario.Validation validation) {
    int largest =
        validation.files().stream().mapToInt(PrivateStoreScenario.FileSize::bytes).max().orElse(0);
    var source = ByteBuffer.allocateDirect(largest);
    return validation.files().stream()
        .map(file -> new StoreFile(StoreName.parse(file.name()), source.limit(file.bytes())))
        .toList();
  }

  /// Applies a golden case's live changes after the solver has captured its inputs.
  private static Optional<JsonObject> standalone(
      PrivateStoreSite site, PrivateStoreScenario.Job job, List<String> args) throws Exception {
    var actual =
        runStandalone(
            site,
            args,
            thread -> {
              if (job.liveChange().isPresent()) {
                var rewritten = new TreeMap<>(job.after()).descendingMap();
                PrivateStoreSite.replaceFiles(site.store(), rewritten);
              }
              if (job.outcome() == PrivateStoreScenario.Outcome.CANCELLED) thread.interrupt();
              else Files.createFile(site.controls().resolve("release"));
            });
    return verifyStandalone(site, job, actual);
  }

  /// Changes the captured inputs at the barrier before the standalone worker completes.
  private static CaseFiles.Run runStandalone(
      PrivateStoreSite site, List<String> args, SolveControl control) throws Exception {
    var run = new FutureTask<>(() -> CaseFiles.run(args, site.root()));
    var thread = Thread.ofPlatform().start(run);
    try {
      awaitCallback(site, run);
      control.entered(thread);
      return run.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
    } finally {
      if (thread.isAlive()) {
        thread.interrupt();
        thread.join(TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS));
      }
    }
  }

  /// Changes the site or cancels the command while its solver waits for release.
  @FunctionalInterface
  private interface SolveControl {
    void entered(Thread command) throws IOException;
  }

  /// Gives a useful early failure when the real command refuses before reaching the callback.
  private static void awaitCallback(PrivateStoreSite site, FutureTask<CaseFiles.Run> standalone)
      throws Exception {
    Path entered = site.controls().resolve("entered");
    boolean ready = CallbackMarker.await(entered, standalone::isDone);
    if (!ready && standalone.isDone()) {
      throw new AssertionError("solver did not run: " + standalone.get().printed());
    }
    assertTrue(ready, "solver did not enter its callback");
  }

  /// Compares event and saved result and proves that standalone never writes the proposal
  /// destinations.
  private static Optional<JsonObject> verifyStandalone(
      PrivateStoreSite site, PrivateStoreScenario.Job job, CaseFiles.Run run) throws IOException {
    boolean done = job.outcome() == PrivateStoreScenario.Outcome.DONE;
    var event = terminal(run, done ? SUCCESS : REFUSED);
    assertEquals(done ? "finished" : "refused", text(event, "event"));
    assertEquals(job.after(), site.readFiles(site.store()));
    assertFalse(
        Files.exists(site.assembly().resolve("data/solved")), "standalone applied solved data");
    assertEquals(
        PrivateStoreSite.DESIGN,
        Files.readString(site.assembly().resolve("track.ae"), StandardCharsets.UTF_8));
    assertTrue(Files.exists(site.controls().resolve("verified")), run.printed());

    if (job.outcome() == PrivateStoreScenario.Outcome.CANCELLED) {
      assertEquals(JsonNull.NULL, event.members().get("result"));
      assertTrue(run.out().contains("\"cause\":\"cancelled\""), run.out());
      try (var jobs = Files.list(site.jobs())) {
        assertEquals(List.of(), jobs.toList(), "cancelled job or its ledger survived");
      }
      return Optional.empty();
    }

    var result = object(event, "result");
    if (result.members().get("edit") instanceof JsonObject) worldReview(site, result);
    verifyResult(site, job, result, "solution");
    Path saved = site.jobs().resolve(text(result, "job")).resolve("result.json");
    assertEquals(result, json(Files.readString(saved, StandardCharsets.UTF_8)));
    if (job.id().equals("replacement-and-creation")) verifyGoldenWire(site, result);
    if (job.before().isEmpty() && job.after().isEmpty()) assertFalse(Files.exists(site.store()));
    return Optional.of(result);
  }

  /// Checks all published paths and content independently of the acceptance state.
  private static void verifyResult(
      PrivateStoreSite site,
      PrivateStoreScenario.Job scenario,
      JsonObject result,
      String solvedName)
      throws IOException {
    String job = text(result, "job");
    String directory = (site.world() ? ".ae-world/jobs/" : ".ae/jobs/") + job + "/";
    assertEquals(scenario.outcome().text(), text(result, "outcome"));
    var files = new ArrayList<String>();
    if (site.world() && result.members().get("edit") instanceof JsonObject) {
      files.add(directory + "bindings.json");
      files.add(directory + "evidence.json");
    }
    if (scenario.outcome() == PrivateStoreScenario.Outcome.DONE) files.add(directory + solvedName);
    for (String name : scenario.expected().files()) files.add(directory + "store/" + name);
    files.sort(CodePointOrder.INSTANCE);
    assertEquals(files, strings(result, "files"));

    var expectedWrites = new TreeMap<String, String>();
    for (String name : scenario.expected().files())
      expectedWrites.put(name, scenario.writes().get(name));
    assertEquals(expectedWrites, site.readFiles(site.root().resolve(directory + "store")));
    for (String file : files) assertTrue(Files.isRegularFile(site.root().resolve(file)), file);

    switch (scenario.expected().status()) {
      case PLAIN, OFFERED -> verifyProposal(site, scenario.expected(), result, solvedName);
      case STORE_MODIFIED -> assertRefusal(result, "store_modified");
      case STOPPED, FAILED, CANCELLED -> {
        assertEquals(JsonNull.NULL, result.members().get("edit"));
        assertEquals(JsonNull.NULL, result.members().getOrDefault("refused", JsonNull.NULL));
      }
    }
  }

  /// Checks the operation order and exact absolute companion moves without applying any of them.
  private static void verifyProposal(
      PrivateStoreSite site,
      PrivateStoreScenario.Expected expected,
      JsonObject result,
      String solvedName)
      throws IOException {
    assertEquals(JsonNull.NULL, result.members().getOrDefault("refused", JsonNull.NULL));
    var changes = documentChanges(result);
    assertEquals(
        (expected.fingerprint().isPresent() ? 2 : 1) + (site.world() ? 2 : 0), changes.size());
    Path job = site.jobs().resolve(text(result, "job"));
    Path staged = job.resolve(solvedName);
    var solved = assertInstanceOf(JsonObject.class, changes.getFirst());
    verifySolvedFile(site, staged, solved);
    if (expected.fingerprint().isEmpty()) return;

    var moves = new ArrayList<JsonValue>();
    for (String name : expected.files()) {
      Path source = job.resolve("store").resolve(name);
      moves.add(
          new JsonObject(
              Map.of(
                  "path", new JsonString(name),
                  "oldUri", new JsonString(source.toUri().toString()),
                  "newUri", new JsonString(site.store().resolve(name).toUri().toString()),
                  "fingerprint", new JsonString(fileFingerprint(source)))));
    }

    var operation =
        new JsonObject(
            Map.of(
                "kind",
                new JsonString("solverStore"),
                "directory",
                new JsonString((site.world() ? "bay/" : "") + PrivateStoreSite.STORE),
                "fingerprint",
                new JsonString(expected.fingerprint().orElseThrow()),
                "solutionFingerprint",
                new JsonString(fileFingerprint(staged)),
                "designFingerprint",
                new JsonString(fileFingerprint(site.assembly().resolve("track.ae"))),
                "files",
                new JsonArray(moves)));
    assertEquals(operation, changes.get(1));
  }

  /// Checks the guarded file independently of any companion move.
  private static void verifySolvedFile(PrivateStoreSite site, Path staged, JsonObject solved)
      throws IOException {
    assertEquals("solvedFile", text(solved, "kind"));
    assertEquals(staged.toUri().toString(), text(solved, "oldUri"));
    assertEquals(solvedDestination(site).toUri().toString(), text(solved, "newUri"));
    assertEquals(site.assembly().resolve("track.ae").toUri().toString(), text(solved, "designUri"));
    assertEquals(fileFingerprint(staged), text(solved, "solutionFingerprint"));
    assertEquals(JsonNull.NULL, solved.members().get("previousFingerprint"));
  }

  /// Compares the wire shape after substituting the fixture's fixed identities and sample digest.
  private static void verifyGoldenWire(PrivateStoreSite site, JsonObject result)
      throws IOException {
    Path fixture = PrivateStoreScenario.GOLDEN.resolve("wire.json");
    var golden = object(json(Files.readString(fixture, StandardCharsets.UTF_8)), "result");
    var operations = PrivateStoreScenario.values(object(golden, "edit"), "documentChanges");
    var actual = storeOperation(result);
    String normalized =
        new String(CanonicalJson.write(actual), StandardCharsets.UTF_8)
            .replace(site.root().toUri().toString(), "file:///site/")
            .replace(".ae-world/jobs/", ".ae/jobs/")
            .replace("bay/data/stores/", "data/stores/")
            .replace(text(result, "job"), text(golden, "job"))
            .replace(PrivateStoreSite.COMPONENT, "org.example.solver")
            .replace(text(actual, "solutionFingerprint"), GOLDEN_ENVELOPE)
            .replace(text(actual, "designFingerprint"), GOLDEN_DESIGN);
    assertEquals(operations.get(1), json(normalized));
  }

  private static JsonObject storeOperation(JsonObject result) {
    return assertInstanceOf(JsonObject.class, documentChanges(result).get(1));
  }

  private static List<JsonValue> documentChanges(JsonObject result) {
    return PrivateStoreScenario.values(object(result, "edit"), "documentChanges");
  }

  private static String fileFingerprint(Path path) throws IOException {
    try (var input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
      return Fingerprint.of(input.readAllBytes()).text();
    }
  }

  /// Covers invalid captures through the real command, not just through API validation.
  @TestFactory
  Stream<DynamicTest> invalidDiskStores() {
    return Arrays.stream(DiskFault.values())
        .map(fault -> dynamicTest(fault.name(), () -> invalidCapture(fault)));
  }

  /// Invalid disk entries and ancestry that cannot be represented by an authoring result.
  private enum DiskFault {
    INVALID_NAME,
    NESTED_DIRECTORY,
    FILE_LINK,
    ROOT_LINK,
    ANCESTOR_LINK,
    LARGE_FILE,
    TOO_MANY_FILES
  }

  /// Rejects a malformed capture before the solver enters and without writing stage data.
  private void invalidCapture(DiskFault fault) throws Exception {
    var site = worldSite(fault.name());
    var scenario = goldenJob("read-only-empty-store");
    site.prepare(scenario);
    Files.createFile(site.controls().resolve("release"));
    putDiskFault(site, fault);

    if (fault == DiskFault.FILE_LINK) {
      assertWorldLinkRefusal(site, site.store().resolve("a"));
      return;
    }
    if (fault == DiskFault.ROOT_LINK) {
      assertWorldLinkRefusal(site, site.store());
      return;
    }
    if (fault == DiskFault.ANCESTOR_LINK) {
      assertWorldLinkRefusal(site, site.store().getParent());
      return;
    }
    var result = object(terminal(CaseFiles.run(SOLVE, site.root()), REFUSED), "result");
    assertInvalidStore(site, result);
    assertFalse(
        Files.exists(site.controls().resolve("entered")), "invalid capture called the solver");
  }

  /// The world refuses symbolic links before opening a worker or interpreting any store.
  private static void assertWorldLinkRefusal(PrivateStoreSite site, Path entry) throws IOException {
    var before = CaseFiles.read(site.root());
    var target = Files.readSymbolicLink(entry);
    var run = CaseFiles.run(SOLVE, site.root());
    assertEquals(REFUSED, run.status(), run::printed);
    assertEquals("", run.err());
    assertEquals(1, run.out().lines().count(), run::printed);
    var event = json(run.out());
    assertEquals("failed", text(event, "event"));
    var fault = object(event, "fault");
    assertEquals("io", text(fault, "kind"));
    assertEquals(site.root().relativize(entry).toString().replace('\\', '/'), text(fault, "path"));
    assertEquals("Symbolic link in world.", text(fault, "message"));
    assertEquals(target, Files.readSymbolicLink(entry));
    CaseFiles.assertSameFiles(before, CaseFiles.read(site.root()));
    assertTrue(Files.notExists(site.jobs()));
    assertTrue(Files.notExists(site.controls().resolve("entered")));
  }

  /// Materializes a single malformed entry or ancestor without placing it in a design input.
  private static void putDiskFault(PrivateStoreSite site, DiskFault fault) throws IOException {
    Path store = site.store();
    Path outside = Files.createDirectory(site.root().resolve(".ae/outside-store"));
    Files.writeString(outside.resolve("a"), "unchanged", StandardCharsets.UTF_8);
    if (fault == DiskFault.ANCESTOR_LINK) {
      Files.createDirectory(outside.resolve(PrivateStoreSite.COMPONENT));
      Files.createDirectories(store.getParent().getParent());
      Files.createSymbolicLink(store.getParent(), outside);
      return;
    }

    Files.createDirectories(store.getParent());
    if (fault == DiskFault.ROOT_LINK) {
      Files.createSymbolicLink(store, outside);
      return;
    }
    Files.createDirectory(store);
    switch (fault) {
      case INVALID_NAME -> Files.createFile(store.resolve("Bad"));
      case NESTED_DIRECTORY -> Files.createDirectories(store.resolve("rail/nested"));
      case FILE_LINK -> Files.createSymbolicLink(store.resolve("a"), outside.resolve("a"));
      case LARGE_FILE -> {
        try (var file = new RandomAccessFile(store.resolve("a").toFile(), "rw")) {
          file.setLength(MAX_FILE_BYTES + 1L);
        }
      }
      case TOO_MANY_FILES -> fillStore(store, MAX_FILES + 1);
      case ROOT_LINK, ANCESTOR_LINK -> throw new AssertionError(fault);
    }
  }

  @TestFactory
  List<DynamicTest> workerChecksTheWholeOverlayBeforeStaging() throws IOException {
    var rows =
        CaseFiles.lines(PrivateStoreScenario.GOLDEN.resolve("acceptance.jsonl")).stream()
            .map(PrivateStoreSite::json)
            .filter(row -> text(row, "phase").equals("overlay"))
            .toList();
    assertFalse(rows.isEmpty());
    return rows.stream().map(row -> dynamicTest(text(row, "id"), () -> checkOverlay(row))).toList();
  }

  /// The real worker captures the full store, invokes the solver and stages only a valid overlay.
  private void checkOverlay(JsonObject row) throws Exception {
    var site = worldSite(text(row, "id"));
    site.prepare(goldenJob("write-only-is-guarded"));
    Files.delete(site.store().resolve("ground.bin"));
    Path proposed = site.controls().resolve("writes");
    Files.delete(proposed.resolve("ground.bin"));

    long count = ((JsonInteger) row.members().get("count")).value();
    long bytes = ((JsonInteger) row.members().get("bytesEach")).value();
    for (int i = 0; i < count; i++) sizeFile(site.store().resolve("n" + i), bytes);
    var writes = object(row, "writes").members();
    for (var entry : writes.entrySet()) {
      sizeFile(proposed.resolve(entry.getKey()), ((JsonInteger) entry.getValue()).value());
    }
    Files.createFile(site.controls().resolve("release"));

    boolean accepted = row.members().get("expected") == JsonBoolean.TRUE;
    var run = CaseFiles.run(SOLVE, site.root());
    var result = object(terminal(run, accepted ? SUCCESS : REFUSED), "result");
    assertTrue(Files.exists(site.controls().resolve("verified")), run.printed());
    if (!accepted) {
      assertInvalidStore(site, result);
      return;
    }
    assertEquals("done", text(result, "outcome"));
    Path directory = site.jobs().resolve(text(result, "job"));
    assertTrue(Files.isRegularFile(directory.resolve("solution")));
    for (var entry : writes.entrySet()) {
      Path staged = directory.resolve("store").resolve(entry.getKey());
      assertEquals(((JsonInteger) entry.getValue()).value(), Files.size(staged));
    }
  }

  private static void sizeFile(Path path, long bytes) throws IOException {
    Files.createDirectories(path.getParent());
    try (var file = new RandomAccessFile(path.toFile(), "rw")) {
      file.setLength(bytes);
    }
  }

  private static void fillStore(Path directory, int count) throws IOException {
    for (int number = 0; number < count; number++)
      Files.createFile(directory.resolve("file_" + number));
  }

  @Test
  void collidingFileAndDirectoryFailBeforeStagingAnything() throws Exception {
    var site = worldSite("conflicting-owner-path");
    site.prepare(goldenJob("write-only-is-guarded"));
    Files.createDirectories(site.store().resolve("rail"));
    Files.createFile(site.controls().resolve("writes/rail"));
    Files.createFile(site.controls().resolve("release"));

    var result = object(terminal(CaseFiles.run(SOLVE, site.root()), REFUSED), "result");
    assertEquals(
        "java.lang.IllegalArgumentException: solver store file rail conflicts with directory rail/",
        text(object(result, "report"), "summary"));
    assertEquals("failed", text(result, "outcome"));
    assertEquals(List.of(), strings(result, "files"));
    Path directory = site.jobs().resolve(text(result, "job"));
    assertFalse(Files.exists(directory.resolve("solution")));
    assertFalse(Files.exists(directory.resolve("store")));
  }

  @Test
  void solverCanReadAnotherBoundOwnersFilesButCannotReplaceThem() throws Exception {
    var site = worldSite("peer-owner");
    var scenario = goldenJob("replacement-and-creation");
    site.prepare(scenario);
    Files.writeString(
        site.assembly().resolve("track.ae"),
        "transport peer { width = 7 }\n",
        StandardCharsets.UTF_8,
        StandardOpenOption.APPEND);
    for (Path directory :
        List.of(
            site.store(), site.controls().resolve("expected"), site.controls().resolve("writes"))) {
      Path owner = Files.createDirectory(directory.resolve("peer"));
      Files.writeString(owner.resolve("ground.bin"), "peer only", StandardCharsets.UTF_8);
    }
    Files.createFile(site.controls().resolve("release"));
    var result = object(terminal(CaseFiles.run(SOLVE, site.root()), REFUSED), "result");
    assertTrue(Files.exists(site.controls().resolve("verified")), "callback observed every owner");
    assertInvalidStore(site, result);
    assertArrayEquals(
        "peer only".getBytes(StandardCharsets.UTF_8),
        reservedBytes(site.assembly(), site.store().resolve("peer/ground.bin")));
  }

  private static void assertInvalidStore(PrivateStoreSite site, JsonObject result) {
    assertEquals("failed", text(result, "outcome"));
    assertEquals(INVALID_STORE, text(object(result, "report"), "summary"));
    assertEquals(List.of(), strings(result, "files"));
    assertEquals(JsonNull.NULL, result.members().get("edit"));

    Path staging = site.jobs().resolve(text(result, "job"));
    assertFalse(Files.exists(staging.resolve("solution")));
    assertFalse(Files.exists(staging.resolve("store")));
  }

  @Test
  void aStoreCompanionNamedLikeSurveyEvidenceStillHasASolveGuard() throws Exception {
    for (String name : List.of("survey.json", "rail/survey.json")) {
      var site = worldSite(name.startsWith("rail/") ? "owned" : "unowned");
      site.prepare(goldenJob("write-only-is-guarded"));
      var writes = site.controls().resolve("writes");
      Files.delete(writes.resolve("ground.bin"));
      Path companion = writes.resolve(name);
      Files.createDirectories(companion.getParent());
      Files.writeString(companion, "{}");
      Files.createFile(site.controls().resolve("release"));
      var result = object(terminal(CaseFiles.run(SOLVE, site.root()), SUCCESS), "result");
      assertTrue(
          strings(result, "files")
              .contains(".ae-world/jobs/" + text(result, "job") + "/store/" + name));
      var offer = PendingSolveSession.JSON.readTree(CanonicalJson.write(result));
      SolveGuardConformanceTest.check(
          site.root(),
          List.of(offer),
          PendingSolveSession.JSON.createObjectNode(),
          true,
          List.of());
    }
  }

  @Test
  void standaloneStagesExactBinaryBytesWithoutWritingTheStore() throws Exception {
    var site = worldSite("binary-companion");
    var scenario = goldenJob("write-only-is-guarded");
    site.prepare(scenario);
    byte[] binary = {0, (byte) 0xff, (byte) 0x80, 10};
    Files.write(site.controls().resolve("writes/ground.bin"), binary);
    Files.createFile(site.controls().resolve("release"));

    var result = object(terminal(CaseFiles.run(SOLVE, site.root()), SUCCESS), "result");
    String directory = ".ae-world/jobs/" + text(result, "job") + "/";
    assertEquals(
        List.of(
            directory + "bindings.json",
            directory + "evidence.json",
            directory + "solution",
            directory + "store/ground.bin"),
        strings(result, "files"));
    assertArrayEquals(
        binary, Files.readAllBytes(site.root().resolve(directory + "store/ground.bin")));
    assertEquals(scenario.before(), site.readFiles(site.store()));
    verifyProposal(site, scenario.expected(), result, "solution");
  }

  @Test
  void lookingUpOnlyAMissingStoreFileMakesTheResultStoreDependent() throws Exception {
    checkSingleRead("file-read-only", PrivateStoreScenario.ReadProbe.MISSING_FILE_ONLY);
  }

  @Test
  void listingOnlyStoreNamesMakesTheResultStoreDependent() throws Exception {
    checkSingleRead("names-read-only", PrivateStoreScenario.ReadProbe.NAMES_ONLY);
  }

  /// The added entry is invisible to the callback but must prevent the offer.
  private void checkSingleRead(String name, PrivateStoreScenario.ReadProbe probe) throws Exception {
    var site = worldSite(name);
    var scenario = goldenJob("added-file-refuses");
    site.prepare(scenario, probe);

    standalone(site, scenario, SOLVE);
  }

  @Test
  void waitingServeResultRechecksTheLiveStoreBeforeItIsProjected() throws Exception {
    var site = site("pending-result");
    var scenario = goldenJob("changed-bytes-refuse");
    site.prepare(scenario);
    withWorker(
        site,
        worker -> {
          worker.request(PrivateStoreWorker.PENDING, "result");
          PrivateStoreSite.replaceFiles(site.store(), scenario.after());
          Files.createFile(site.controls().resolve("release"));
          worker.awaitEnd();

          verifyResult(site, scenario, worker.response(PrivateStoreWorker.PENDING), "solution");
          assertTrue(Files.exists(site.controls().resolve("verified")));
          assertEquals(scenario.after(), site.readFiles(site.store()));
        });
    assertJobsRemoved(site);
  }

  @Test
  void waitingServeResultFingerprintsTheCapturedTextRatherThanTheSavedFile() throws Exception {
    var site = site("offer-with-overlay");
    var scenario = goldenJob("replacement-and-creation");
    site.prepare(scenario);
    withWorker(
        site,
        worker -> {
          Path design = site.root().resolve("track.ae");
          String saved = PrivateStoreSite.DESIGN.replace("7", "8");
          Files.writeString(design, saved, StandardCharsets.UTF_8);
          final long version = 4;
          worker.resultWithBuffer(PrivateStoreWorker.PENDING, PrivateStoreSite.DESIGN, version);
          Files.createFile(site.controls().resolve("release"));
          worker.awaitEnd();

          var offer = worker.response(PrivateStoreWorker.PENDING);
          String fingerprint = text(storeOperation(offer), "designFingerprint");
          byte[] effective = PrivateStoreSite.DESIGN.getBytes(StandardCharsets.UTF_8);
          assertEquals(Fingerprint.of(effective).text(), fingerprint);
          assertNotEquals(fileFingerprint(design), fingerprint);
          var change = assertInstanceOf(JsonObject.class, documentChanges(offer).getFirst());
          assertEquals(new JsonInteger(version), change.members().get("version"));
          assertUnapplied(site, scenario.before(), saved);
        });
  }

  @Test
  void serveCanAcceptAfterRestoringTheStoreAndDiscardOnlyTheStaging() throws Exception {
    var site = site("serve-accept");
    var scenario = goldenJob("replacement-and-creation");
    site.prepare(scenario);
    Path foreign = site.store().resolveSibling("fixture.transport");
    PrivateStoreSite.replaceFiles(foreign, Map.of("deleted/ground.bin", "element component"));
    withWorker(site, worker -> acceptAfterRecheck(site, worker, scenario));

    var expected = new TreeMap<>(scenario.before());
    expected.putAll(scenario.writes());
    assertEquals(expected, site.readFiles(site.store()));
    assertEquals(Map.of("deleted/ground.bin", "element component"), site.readFiles(foreign));
    assertJobsRemoved(site);
  }

  /// Refuses a link with identical bytes, honors earlier text refusals and accepts after repair.
  private static void acceptAfterRecheck(
      PrivateStoreSite site, PrivateStoreWorker worker, PrivateStoreScenario.Job scenario)
      throws Exception {
    Files.createFile(site.controls().resolve("release"));
    worker.awaitEnd();
    worker.request(PrivateStoreWorker.PENDING, "result");
    var clean = worker.response(PrivateStoreWorker.PENDING);
    verifyResult(site, scenario, clean, "solution");
    assertEquals(scenario.before(), site.readFiles(site.store()));

    Path original = site.store().resolve("ground.bin");
    Path sameBytes = Files.move(original, site.controls().resolve("same-bytes"));
    Files.createSymbolicLink(original, sameBytes);
    worker.request(PrivateStoreWorker.RESULT, "result");
    var stale = worker.response(PrivateStoreWorker.RESULT);
    assertRefusal(stale, "store_modified");
    assertEquals(clean.members().get("files"), stale.members().get("files"));
    assertEquals(clean.members().get("report"), stale.members().get("report"));

    Path design = site.root().resolve("track.ae");
    Files.writeString(design, PrivateStoreSite.DESIGN.replace("7", "8"), StandardCharsets.UTF_8);
    final long refusal = 6;
    worker.request(refusal, "result");
    assertRefusal(worker.response(refusal), "content_modified");
    Files.writeString(design, PrivateStoreSite.DESIGN, StandardCharsets.UTF_8);
    Files.delete(original);
    Files.move(sameBytes, original);

    final long restored = 7;
    worker.request(restored, "result");
    var accepted = worker.response(restored);
    assertEquals(clean, accepted);
    applyProposal(site, workerSolution(site, worker), accepted);
    worker.request(PrivateStoreWorker.DISCARD, "discard");
    worker.assertAcknowledged(PrivateStoreWorker.DISCARD);
    assertFalse(Files.exists(site.jobs().resolve(text(accepted, "job"))));
    assertEquals(PrivateStoreSite.DESIGN, Files.readString(design));
  }

  @Test
  void fileOffersKeepTheirNamesWhenDirectoriesAppearAfterCompletion() throws Exception {
    var site = site("post-guard\\paths");
    var scenario = goldenJob("write-only-is-guarded");
    site.prepare(scenario);
    withWorker(
        site,
        worker -> {
          var clean = finishOffer(site, worker);
          var solved = offeredData(clean);
          Files.createDirectories(solved);
          worker.request(6, "result");
          var changed = worker.response(6);
          assertEquals(clean, changed);
          assertRejected(site, worker, changed, "invalid_source");

          var move = companionMoves(clean).getFirst();
          Path target = Path.of(URI.create(text(move, "newUri")));
          Files.deleteIfExists(target);
          Files.createDirectories(target);
          worker.request(7, "result");
          assertRefusal(worker.response(7), "store_modified");

          var record = object(worker.completedJobs(), worker.job());
          var capture = object(record, "acceptance");
          var guard = WorkerResult.StoreAcceptance.read(capture).orElseThrow();
          assertEquals(
              storeOperation(clean),
              guard.edit(site.root(), text(capture, "file"), text(capture, "element")));
        });
  }

  @Test
  void standaloneRefusesAChangedDestinationBeforeOfferingAnyChanges() throws Exception {
    var site = worldSite("standalone\\paths");
    var scenario = goldenJob("write-only-is-guarded");
    site.prepare(scenario);
    Path solved = solvedDestination(site);

    var run =
        runStandalone(
            site,
            SOLVE,
            _ -> {
              Files.createDirectories(solved);
              Files.createFile(site.controls().resolve("release"));
            });
    var result = object(terminal(run, REFUSED), "result");
    Path job = site.jobs().resolve(text(result, "job"));
    assertEquals(result, json(Files.readString(job.resolve("result.json"))));
    assertEquals("failed", text(result, "outcome"));
    assertEquals(JsonNull.NULL, result.members().get("edit"));
    assertEquals(List.of(), strings(result, "files"));
    assertTrue(text(object(result, "report"), "summary").contains("bay/data/solved/rail.answer"));
    assertTrue(Files.notExists(site.root().resolve(".ae-world/bindings/bay.json")));
    assertTrue(Files.isDirectory(solved));
    assertEquals(scenario.before(), site.readFiles(site.store()));
  }

  @Test
  void anEarlierOfferCannotAcceptDifferentCompanionBytesAtTheSameJobPaths() throws Exception {
    var site = site("rerun-offer");
    var scenario = goldenJob("write-only-is-guarded");
    site.prepare(scenario);
    var offers = new ArrayList<JsonObject>();
    withWorker(
        site,
        worker -> {
          var first = finishOffer(site, worker);
          verifyResult(site, scenario, first, "solution");
          offers.add(first);
        });
    var first = offers.getFirst();

    CaseFiles.delete(site.controls());
    site.prepare(scenario);
    Files.writeString(
        site.controls().resolve("writes/ground.bin"), "rerun", StandardCharsets.UTF_8);

    withWorker(
        site,
        worker -> {
          var second = finishOffer(site, worker);
          verifyProposal(site, scenario.expected(), second, "solution");
          assertEquals(text(first, "job"), text(second, "job"));
          assertEquals(strings(first, "files"), strings(second, "files"));
          assertEquals(documentChanges(first).getFirst(), documentChanges(second).getFirst());
          assertNotEquals(storeOperation(first), storeOperation(second));

          var originalMove = companionMoves(first).getFirst();
          var rerunMove = companionMoves(second).getFirst();
          assertEquals(text(originalMove, "oldUri"), text(rerunMove, "oldUri"));
          assertEquals(text(originalMove, "newUri"), text(rerunMove, "newUri"));
          assertNotEquals(text(originalMove, "fingerprint"), text(rerunMove, "fingerprint"));

          assertRejected(site, worker, first, "staged_modified");
          assertUnapplied(site, scenario.before(), PrivateStoreSite.DESIGN);
          applyProposal(site, workerSolution(site, worker), second);
          assertEquals(Map.of("ground.bin", "rerun"), site.readFiles(site.store()));
        });
  }

  @Test
  void anEmptyStoreGuardRequiresDirectoriesEvenWithoutCompanionMoves() throws Exception {
    var site = site("empty-store-path");
    site.prepare(goldenJob("read-only-empty-store"));
    withWorker(
        site,
        worker -> {
          var offer = finishOffer(site, worker);
          Path stores = Files.createDirectories(site.store().getParent());
          for (Path path : List.of(site.store(), stores)) {
            Files.deleteIfExists(path);
            Files.writeString(path, "not a directory");
            assertRejected(site, worker, offer, "invalid_source");
            assertEquals("not a directory", Files.readString(path));
            assertFalse(Files.exists(solvedDestination(site)));
            Files.delete(path);
          }
          applyProposal(site, workerSolution(site, worker), offer);
          assertTrue(Files.isRegularFile(solvedDestination(site)));
        });
  }

  @Test
  void aPreviouslyOfferedEditRechecksStoreAndDesignAtAcceptance() throws Exception {
    var site = site("stale-acceptance");
    var scenario = goldenJob("replacement-and-creation");
    site.prepare(scenario);
    withWorker(
        site,
        worker -> {
          var offer = finishOffer(site, worker);
          var modified = new TreeMap<>(scenario.before());
          modified.put("ground.bin", "changed after offer");
          PrivateStoreSite.replaceFiles(site.store(), modified);

          assertRejected(site, worker, offer, "store_modified");
          assertUnapplied(site, modified, PrivateStoreSite.DESIGN);

          PrivateStoreSite.replaceFiles(site.store(), scenario.before());
          var empty = Files.createDirectory(site.store().resolve("unused"));
          assertRejected(site, worker, offer, "store_modified");
          Files.delete(empty);
          Path design = site.root().resolve("track.ae");
          String changed = PrivateStoreSite.DESIGN + "// changed after offer\n";
          Files.writeString(design, changed, StandardCharsets.UTF_8);

          assertRejected(site, worker, offer, "design_modified");
          assertUnapplied(site, scenario.before(), changed);
        });
  }

  @Test
  void aSecondOpenClientCannotAcceptAgainstTheFirstClientsInstalledFile() throws Exception {
    var site = site("stale-open-buffer");
    var scenario = goldenJob("read-only-empty-store");
    site.prepare(scenario);
    withWorker(
        site,
        worker -> {
          var result = finishOffer(site, worker);
          var version = new JsonInteger(7);
          var changes = new ArrayList<>(documentChanges(result));
          var edit = assertInstanceOf(JsonObject.class, changes.getFirst());
          changes.set(0, withMember(edit, "version", version));
          var offer =
              withMember(
                  result,
                  "edit",
                  new JsonObject(Map.of("documentChanges", new JsonArray(changes))));
          assertEquals(List.of(), companionMoves(offer));
          var first = new DesignView(PrivateStoreSite.DESIGN, version);
          var second = new DesignView(PrivateStoreSite.DESIGN, version);
          var solution = workerSolution(site, worker);

          applyProposal(site, solution, offer, first, SolverStoreConformanceTest::syncFile);
          var design = site.root().resolve("track.ae");
          var committed = Files.readString(design, StandardCharsets.UTF_8);
          assertEquals(second.buffer().read(), committed);
          var refusal =
              assertThrows(
                  IOException.class,
                  () ->
                      applyProposal(
                          site, solution, offer, second, SolverStoreConformanceTest::syncFile));

          assertEquals("destination_modified", refusal.getMessage());
          assertEquals(committed, Files.readString(design, StandardCharsets.UTF_8));
          assertEquals(scenario.before(), site.readFiles(site.store()));
        });
  }

  @TestFactory
  List<DynamicTest> generatedAcceptanceTransactions() {
    return AcceptanceMatrix.tests(temporary);
  }

  @TestFactory
  List<DynamicTest> unreadableAcceptanceInputs() throws IOException {
    var rows =
        CaseFiles.lines(PrivateStoreScenario.GOLDEN.resolve("acceptance.jsonl")).stream()
            .map(PrivateStoreSite::json)
            .filter(row ->
                row.members().get("verifies") instanceof JsonArray ids
                    && ids.elements().contains(new JsonString("R-SERVE-150")))
            .toList();
    assertEquals(14, rows.size());
    return rows.stream()
        .map(row -> dynamicTest(text(row, "id"), () -> unreadableInput(row)))
        .toList();
  }

  /// The offer and its preconditions match before one input loses read permission.
  private void unreadableInput(JsonObject row) throws Exception {
    org.junit.jupiter.api.Assumptions.assumeTrue(
        Files.getFileStore(temporary).supportsFileAttributeView(PosixFileAttributeView.class),
        "filesystem lacks POSIX permissions");
    var site = site(text(row, "id"));
    boolean readOnly = text(row, "id").equals("unlistable-unoffered-owner");
    site.prepare(goldenJob(readOnly ? "read-only-empty-store" : "write-only-is-guarded"));
    if (readOnly) Files.createDirectories(site.store().resolve("rail"));
    if (text(row, "id").equals("unlistable-owner")) {
      Files.createDirectory(site.store().resolve("rail"));
      Files.createDirectories(site.controls().resolve("writes/rail"));
      Files.writeString(site.controls().resolve("writes/rail/new"), "new store");
    }
    withWorker(
        site,
        worker -> {
          var actual = finishOffer(site, worker);
          Path solution = workerSolution(site, worker);
          var changes = new ArrayList<>(documentChanges(actual));
          var solved = (JsonObject) changes.getFirst();
          Path target;
          Path manifest = site.root().resolve(".ae/solver-store-accept.pending/manifest");
          Path buffer = site.controls().resolve("editor-buffer");
          JsonValue version = JsonNull.NULL;
          if (row.members().containsKey("pending")) {
            Files.createDirectory(manifest.getParent());
            target = Files.writeString(manifest, "1");
          } else if (row.members().get("openBuffer") instanceof JsonObject open) {
            target = Files.writeString(buffer, PrivateStoreSite.DESIGN);
            version = open.members().get("version");
            solved = withMember(solved, "version", version);
          } else {
            boolean directory = row.members().containsKey("unlistable");
            target =
                fixtureInput(site, solution, text(row, directory ? "unlistable" : "unreadable"));
            if (directory) Files.createDirectories(target);
            if (row.members().get("previous") instanceof JsonString previous) {
              Files.createDirectories(target.getParent());
              Files.writeString(target, previous.value());
              solved =
                  withMember(
                      solved, "previousFingerprint", new JsonString(fileFingerprint(target)));
            }
          }

          changes.set(0, solved);
          var offer =
              withMember(
                  actual,
                  "edit",
                  new JsonObject(Map.of("documentChanges", new JsonArray(changes))));
          var view =
              new DesignView(
                  () -> Files.readString(buffer),
                  version,
                  Set.of(),
                  () -> Files.notExists(manifest) || Files.readString(manifest).equals("1"));
          var before = protectedInputs(site, solution);
          var original = Files.getPosixFilePermissions(target);
          boolean directory = Files.isDirectory(target);
          try {
            Files.setPosixFilePermissions(
                target, PosixFilePermissions.fromString(directory ? "-wx------" : "---------"));
            assertFalse(
                Files.isReadable(target), "POSIX test process must not bypass read permissions");
            var failure =
                assertThrows(
                    IOException.class,
                    () ->
                        applyProposal(
                            site, solution, offer, view, SolverStoreConformanceTest::syncFile));
            assertEquals(
                PrivateStoreScenario.values(row, "expected").getFirst(),
                new JsonString(failure.getMessage()));
            org.junit.jupiter.api.Assertions.assertNull(failure.getCause());
          } finally {
            Files.setPosixFilePermissions(target, original);
          }
          assertEquals(before, protectedInputs(site, solution));
        });
  }

  /// Rebinds the fixture context's identities to the real worker job and element.
  private static Path fixtureInput(PrivateStoreSite site, Path solution, String relative)
      throws IOException {
    var context =
        json(Files.readString(PrivateStoreScenario.GOLDEN.resolve("acceptance-context.json")));
    Path path = Path.of(relative);
    Path job = Path.of(text(context, "job"));
    if (path.startsWith(job)) return solution.getParent().resolve(job.relativize(path));
    if (relative.equals(text(context, "design"))) return site.root().resolve("track.ae");
    String element = text(context, "element");
    if (relative.equals("data/solved/" + element + "." + text(context, "member")))
      return solvedDestination(site);
    Path store = Path.of("data/stores", text(context, "component"));
    if (!path.startsWith(store)) return site.root().resolve(path).normalize();
    var child = store.relativize(path);
    if (child.startsWith(element))
      return site.store().resolve("rail").resolve(Path.of(element).relativize(child));
    return site.store().resolve(child);
  }

  /// Includes empty directories and complete bytes, not just the first destination that would
  /// change.
  private static Map<Path, String> protectedInputs(PrivateStoreSite site, Path solution)
      throws IOException {
    var state = new TreeMap<Path, String>();
    for (var root :
        List.of(
            site.root().resolve("track.ae"),
            site.root().resolve("data"),
            solution.getParent(),
            site.root().resolve(".ae/solver-store-accept.pending"))) {
      if (Files.notExists(root)) continue;
      try (var paths = Files.walk(root)) {
        for (var path : paths.toList())
          state.put(
              site.root().relativize(path),
              Files.isDirectory(path) ? "directory" : fileFingerprint(path));
      }
    }
    return state;
  }

  @TestFactory
  List<DynamicTest> listedDestinationSpellings() throws IOException {
    var rows =
        CaseFiles.lines(PrivateStoreScenario.GOLDEN.resolve("acceptance.jsonl")).stream()
            .map(PrivateStoreSite::json)
            .filter(row -> row.members().containsKey("listedDirectory"))
            .toList();
    assertEquals(5, rows.size());
    return rows.stream()
        .map(row -> dynamicTest(text(row, "id"), () -> checkListedSpelling(row)))
        .toList();
  }

  /// Renames the boundary after a real offer, without changing the bytes the worker saw.
  private void checkListedSpelling(JsonObject row) throws Exception {
    var site = site(text(row, "id"));
    String job =
        row.members().get("noStore") == JsonBoolean.TRUE
            ? "missing-store-and-legacy-result"
            : "read-only-empty-store";
    site.prepare(goldenJob(job));
    withWorker(
        site,
        worker -> {
          var offer = finishOffer(site, worker);
          Path variant = site.root().resolve(text(row, "listedDirectory"));
          String expected = variant.getFileName().toString().toLowerCase(java.util.Locale.ROOT);
          Path canonical = Files.createDirectories(variant.resolveSibling(expected));
          // The intermediate name forces a case-only rename even if both paths resolve to one
          // inode.
          Path temporary = Files.move(canonical, canonical.resolveSibling("rename-boundary"));
          Files.move(temporary, variant);

          JsonValue version =
              row.members().get("openBuffer") instanceof JsonObject open
                  ? open.members().get("version")
                  : JsonNull.NULL;
          var retired =
              row.members().get("retired") == JsonBoolean.TRUE
                  ? Set.of(OfferDecoder.decode(site.root(), offer).identity())
                  : Set.<CanonicalOffer.Identity>of();
          var view = new DesignView(PrivateStoreSite.DESIGN, version, retired, Recovery.COMPLETE);
          var refused =
              assertThrows(
                  IOException.class,
                  () ->
                      applyProposal(
                          site,
                          workerSolution(site, worker),
                          offer,
                          view,
                          SolverStoreConformanceTest::syncFile));
          assertEquals(
              PrivateStoreScenario.values(row, "expected").getFirst(),
              new JsonString(refused.getMessage()));

          assertFalse(Files.exists(solvedDestination(site)));
          assertEquals(PrivateStoreSite.DESIGN, Files.readString(site.root().resolve("track.ae")));
          try (var entries = Files.list(variant.getParent())) {
            var names = entries.map(file -> file.getFileName().toString()).toList();
            assertTrue(names.contains(variant.getFileName().toString()));
            assertFalse(names.contains(expected));
          }
        });
  }

  @TestFactory
  List<DynamicTest> orderedAcceptanceRefusals() throws IOException {
    var rows =
        CaseFiles.lines(PrivateStoreScenario.GOLDEN.resolve("acceptance.jsonl")).stream()
            .map(PrivateStoreSite::json)
            .filter(row ->
                text(row, "id").startsWith("precedence-")
                    || (text(row, "id").startsWith("missing-")
                        && row.members().containsKey("companions")))
            .toList();
    assertEquals(12, rows.size());
    return rows.stream()
        .map(row -> dynamicTest(text(row, "id"), () -> checkGuardRow(row)))
        .toList();
  }

  /// Starts with a genuine offer and changes only the inputs the shared trace names.
  private void checkGuardRow(JsonObject row) throws Exception {
    var site = site(text(row, "id"));
    site.prepare(goldenJob("write-only-is-guarded"));
    withWorker(
        site,
        worker -> {
          var actual = finishOffer(site, worker);
          Path solution = workerSolution(site, worker);
          var offer = guardRowOffer(site, actual, row);
          applyGuardRowDiskChanges(site, solution, row);
          var view = guardRowDesignView(site, offer, row);
          var refusal =
              assertThrows(
                  IOException.class,
                  () ->
                      applyProposal(
                          site, solution, offer, view, SolverStoreConformanceTest::syncFile));
          assertEquals(
              PrivateStoreScenario.values(row, "expected").getFirst(),
              new JsonString(refusal.getMessage()));
        });
  }

  private static JsonObject guardRowOffer(
      PrivateStoreSite site, JsonObject actual, JsonObject row) {
    var changes = new ArrayList<>(documentChanges(actual));
    var solved = (JsonObject) changes.getFirst();
    var store = (JsonObject) changes.getLast();
    var input = row.members();
    if (input.get("openBuffer") instanceof JsonObject open)
      solved = withMember(solved, "version", open.members().get("offeredVersion"));
    if (input.containsKey("designUri"))
      solved =
          withMember(
              solved,
              "designUri",
              new JsonString(
                  text(row, "designUri").replace("/site/", site.root().toUri().getRawPath())));
    if (input.get("unsupported") == JsonBoolean.TRUE)
      solved = withMember(solved, "kind", new JsonString("other"));
    store = overrideGuardFingerprint(store, row, "storeDesign", "designFingerprint");
    store = overrideGuardFingerprint(store, row, "storeSolution", "solutionFingerprint");
    changes.set(0, solved);
    changes.set(1, store);
    return withMember(
        actual, "edit", new JsonObject(Map.of("documentChanges", new JsonArray(changes))));
  }

  private static JsonObject overrideGuardFingerprint(
      JsonObject store, JsonObject row, String fixtureField, String offerField) {
    if (!row.members().containsKey(fixtureField)) return store;
    var fingerprint = Fingerprint.of(text(row, fixtureField).getBytes(StandardCharsets.UTF_8));
    return withMember(store, offerField, new JsonString(fingerprint.text()));
  }

  private static void applyGuardRowDiskChanges(PrivateStoreSite site, Path solution, JsonObject row)
      throws IOException {
    for (String step : strings(row, "steps")) {
      switch (step) {
        case "modify-design" -> Files.writeString(site.root().resolve("track.ae"), "external");
        case "modify-data" -> {
          Path data = solvedDestination(site);
          Files.createDirectories(data.getParent());
          Files.writeString(data, "external");
        }
        case "modify-store" ->
            Files.writeString(site.store().resolve(text(row, "modifiedPath")), "external");
        case "accept" -> {}
        default -> throw new AssertionError(step);
      }
    }
    if (row.members().get("solution") == JsonNull.NULL) Files.delete(solution);
    for (var value : PrivateStoreScenario.values(row, "companions")) {
      var move = (JsonObject) value;
      if (move.members().get("staged") == JsonNull.NULL)
        Files.delete(solution.getParent().resolve("store").resolve(text(move, "path")));
    }
  }

  private static DesignView guardRowDesignView(
      PrivateStoreSite site, JsonObject offer, JsonObject row) throws IOException {
    var input = row.members();
    JsonValue version = JsonNull.NULL;
    String buffer = "";
    if (input.get("openBuffer") instanceof JsonObject open) {
      version = open.members().get("version");
      String text = text(open, "text");
      buffer = text.equals("old design") ? PrivateStoreSite.DESIGN : text;
    }
    var retired =
        input.get("retired") == JsonBoolean.TRUE && input.get("unsupported") != JsonBoolean.TRUE
            ? Set.of(OfferDecoder.decode(site.root(), offer).identity())
            : Set.<CanonicalOffer.Identity>of();
    Recovery recovery =
        new JsonString("failed").equals(input.get("recovery"))
            ? Recovery.FAILED
            : Recovery.COMPLETE;
    return new DesignView(buffer, version, retired, recovery);
  }

  @Test
  void acceptanceRejectsSolvedBytesChangedAfterProjection() throws Exception {
    var site = site("stale-solved-envelope");
    var scenario = goldenJob("replacement-and-creation");
    site.prepare(scenario);
    withWorker(
        site,
        worker -> {
          var offer = finishOffer(site, worker);
          Path staged = workerSolution(site, worker);
          Files.writeString(staged, "not the reviewed envelope", StandardCharsets.UTF_8);

          assertRejected(site, worker, offer, "staged_modified");
          assertUnapplied(site, scenario.before(), PrivateStoreSite.DESIGN);
        });
  }

  @Test
  void acceptanceRejectsIdenticalBytesFromTheWrongStagedSource() throws Exception {
    var site = site("wrong-companion-source");
    var scenario = goldenJob("replacement-and-creation");
    site.prepare(scenario);
    withWorker(
        site,
        worker -> {
          var offer = finishOffer(site, worker);
          var moves = companionMoves(offer);
          var last = moves.getLast();
          Path source = Path.of(URI.create(text(last, "oldUri")));
          Path wrongDirectory = Files.createDirectory(source.getParent().resolve("other"));
          Path wrong = Files.copy(source, wrongDirectory.resolve(source.getFileName()));
          assertEquals(text(last, "fingerprint"), fileFingerprint(wrong));

          var alteredMoves = new ArrayList<JsonValue>(moves);
          alteredMoves.removeLast();
          alteredMoves.add(withMember(last, "oldUri", new JsonString(wrong.toUri().toString())));
          var operation = withMember(storeOperation(offer), "files", new JsonArray(alteredMoves));
          var changes = new ArrayList<>(documentChanges(offer));
          changes.set(1, operation);
          var invalidEdit = new JsonObject(Map.of("documentChanges", new JsonArray(changes)));
          var invalid = withMember(offer, "edit", invalidEdit);

          Files.writeString(site.root().resolve("track.ae"), "external");
          assertRejected(site, worker, invalid, "invalid_source");
          assertUnapplied(site, scenario.before(), "external");
          assertEquals(-1L, Files.mismatch(source, wrong));
        });
  }

  @Test
  void existingSolvedDataMustMatchTheFullEnvelopeBeforeAcceptance() throws Exception {
    var site = site("existing-data");
    var scenario = goldenJob("replacement-and-creation");
    site.prepare(scenario);
    withWorker(
        site,
        worker -> {
          var offer = finishOffer(site, worker);
          Path data = offeredData(offer);
          Path design = site.root().resolve("track.ae");
          String conflict = "different bytes at the same name";
          Files.createDirectories(data.getParent());
          Files.writeString(data, conflict, StandardCharsets.UTF_8);

          assertRejected(site, worker, offer, "destination_modified");
          assertArrayEquals(
              conflict.getBytes(StandardCharsets.UTF_8), reservedBytes(site.root(), data));
          assertEquals(scenario.before(), site.readFiles(site.store()));
          assertEquals(PrivateStoreSite.DESIGN, Files.readString(design, StandardCharsets.UTF_8));

          Path solution = workerSolution(site, worker);
          Files.copy(solution, data, StandardCopyOption.REPLACE_EXISTING);
          assertRejected(site, worker, offer, "destination_modified");
          Files.delete(data);
          applyProposal(site, solution, offer);
          assertEquals(-1L, Files.mismatch(solution, data));
          var expected = new TreeMap<>(scenario.before());
          expected.putAll(scenario.writes());
          assertEquals(expected, site.readFiles(site.store()));
        });
  }

  @Test
  void aSolvedDataDestinationLinkIsRefusedEvenWithMatchingBytes() throws Exception {
    var site = site("linked-solved-destination");
    var scenario = goldenJob("replacement-and-creation");
    site.prepare(scenario);
    withWorker(
        site,
        worker -> {
          var offer = finishOffer(site, worker);
          Path data = offeredData(offer);
          Path solution = workerSolution(site, worker);
          Path outside = Files.copy(solution, temporary.resolve("solved-outside-site.bin"));
          Files.createDirectories(data.getParent());
          Files.createSymbolicLink(data, outside);
          assertEquals(
              text(storeOperation(offer), "solutionFingerprint"), fileFingerprint(outside));

          assertRejected(site, worker, offer, "invalid_source");

          assertEquals(outside, Files.readSymbolicLink(data));
          assertEquals(-1L, Files.mismatch(solution, outside));
          assertEquals(scenario.before(), site.readFiles(site.store()));
          assertEquals(
              PrivateStoreSite.DESIGN,
              Files.readString(site.root().resolve("track.ae"), StandardCharsets.UTF_8));
        });
  }

  @Test
  void failureBeforeCommitRestoresCompanionsAndSolvedData() throws Exception {
    var site = site("rollback-acceptance");
    var scenario = goldenJob("replacement-and-creation");
    site.prepare(scenario);
    withWorker(
        site,
        worker -> {
          var offer = finishOffer(site, worker);
          Path solution = workerSolution(site, worker);
          Path data = offeredData(offer);
          var appliedStore = new TreeMap<>(scenario.before());
          appliedStore.putAll(scenario.writes());
          var injected = new IOException("solved file sync failed before commit");

          var failure =
              assertThrows(
                  IOException.class,
                  () ->
                      applyProposal(
                          site,
                          solution,
                          offer,
                          installed -> {
                            assertEquals(appliedStore, site.readFiles(site.store()));
                            assertEquals(-1L, Files.mismatch(solution, data));
                            syncFile(installed);
                            throw injected;
                          }));

          assertEquals(injected, failure);
          assertEquals(0, failure.getSuppressed().length);
          assertUnapplied(site, scenario.before(), PrivateStoreSite.DESIGN);
          verifyResult(site, scenario, offer, "solution");
        });
  }

  @Test
  void rollbackRemovesAnOwnerCreatedByTheFailedAcceptance() throws Exception {
    var site = site("new-owner-rollback");
    var scenario = goldenJob("write-only-is-guarded");
    site.prepare(scenario);
    Files.createDirectories(site.controls().resolve("writes/rail"));
    Files.writeString(site.controls().resolve("writes/rail/new.bin"), "owned");
    Path owner = site.store().resolve("rail");
    assertTrue(Files.notExists(owner));
    withWorker(
        site,
        worker -> {
          var offer = finishOffer(site, worker);
          var injected = new IOException("sync failed");
          var failure =
              assertThrows(
                  IOException.class,
                  () ->
                      applyProposal(
                          site,
                          workerSolution(site, worker),
                          offer,
                          installed -> {
                            assertArrayEquals(
                                "owned".getBytes(StandardCharsets.UTF_8),
                                reservedBytes(site.root(), owner.resolve("new.bin")));
                            throw injected;
                          }));
          assertEquals(injected, failure);
          assertTrue(Files.notExists(owner));
          assertUnapplied(site, scenario.before(), PrivateStoreSite.DESIGN);
        });
  }

  @Test
  @DisabledOnOs(
      value = OS.WINDOWS,
      disabledReason = "The test keeps new files out of the folder with Unix permissions.")
  void serveStagesCompanionsWithAReadOnlySiteRoot() throws Exception {
    var site = site("read-only-root");
    var scenario = goldenJob("replacement-and-creation");
    site.prepare(scenario);
    var permissions = Files.getPosixFilePermissions(site.root());
    try {
      Files.setPosixFilePermissions(
          site.root(), java.nio.file.attribute.PosixFilePermissions.fromString("r-xr-xr-x"));
      withWorker(
          site, worker -> verifyResult(site, scenario, finishOffer(site, worker), "solution"));
    } finally {
      Files.setPosixFilePermissions(site.root(), permissions);
    }
  }

  @Test
  void serveWillNotStageGuardedArtifactsThroughACompanionDirectoryLink() throws Exception {
    var site = site("linked-staging");
    var scenario = goldenJob("replacement-and-creation");
    site.prepare(scenario);
    Path outside = Files.createDirectory(site.root().resolve("outside"));
    Files.writeString(outside.resolve("ground.bin"), "untouched", StandardCharsets.UTF_8);
    withWorker(
        site,
        worker -> {
          Path solution = workerSolution(site, worker);
          Path stagedStore = solution.getParent().resolve("store");
          Files.createSymbolicLink(stagedStore, outside);
          Files.createFile(site.controls().resolve("release"));
          worker.awaitEnd();
          worker.request(PrivateStoreWorker.RESULT, "result");
          var result = worker.response(PrivateStoreWorker.RESULT);
          assertEquals("failed", text(result, "outcome"));
          assertEquals(
              "java.lang.IllegalArgumentException: cannot stage store",
              text(object(result, "report"), "summary"));

          assertTrue(Files.exists(site.controls().resolve("verified")));
          assertEquals(Map.of("ground.bin", "untouched"), site.readFiles(outside));
          assertUnapplied(site, scenario.before(), PrivateStoreSite.DESIGN);
        });
  }

  /// Finishes the active solve and asks for its reviewed proposal without touching the site.
  private static JsonObject finishOffer(PrivateStoreSite site, PrivateStoreWorker worker)
      throws Exception {
    Files.createFile(site.controls().resolve("release"));
    worker.awaitEnd();
    worker.request(PrivateStoreWorker.RESULT, "result");
    return worker.response(PrivateStoreWorker.RESULT);
  }

  private static List<JsonObject> companionMoves(JsonObject result) {
    return PrivateStoreScenario.values(storeOperation(result), "files").stream()
        .map(JsonObject.class::cast)
        .toList();
  }

  private static JsonObject withMember(JsonObject value, String key, JsonValue replacement) {
    var members = new TreeMap<>(value.members());
    members.put(key, replacement);
    return new JsonObject(members);
  }

  private static Path offeredData(JsonObject offer) {
    var rename = assertInstanceOf(JsonObject.class, documentChanges(offer).getFirst());
    return Path.of(URI.create(text(rename, "newUri")));
  }

  /// Verifies a refusal distinguishes the invalid input from any later disk-write failure.
  private static void assertRejected(
      PrivateStoreSite site, PrivateStoreWorker worker, JsonObject offer, String reason) {
    Path solution = workerSolution(site, worker);
    var failure = assertThrows(IOException.class, () -> applyProposal(site, solution, offer));
    assertEquals(reason, failure.getMessage());
  }

  /// A rejected or rolled-back offer has not altered any of its three destination classes.
  private static void assertUnapplied(
      PrivateStoreSite site, Map<String, String> store, String design) throws IOException {
    assertFalse(Files.exists(site.root().resolve("data/solved")));
    assertEquals(store, site.readFiles(site.store()));
    assertEquals(design, Files.readString(site.root().resolve("track.ae"), StandardCharsets.UTF_8));
  }

  @Test
  void serveDiscardDeclinesTheStoreMoves() throws Exception {
    var site = site("serve-decline");
    var scenario = goldenJob("replacement-and-creation");
    site.prepare(scenario);
    withWorker(
        site,
        worker -> {
          Files.createFile(site.controls().resolve("release"));
          worker.awaitEnd();
          worker.request(PrivateStoreWorker.RESULT, "result");
          var result = worker.response(PrivateStoreWorker.RESULT);
          verifyResult(site, scenario, result, "solution");

          worker.request(PrivateStoreWorker.DISCARD, "discard");
          worker.assertAcknowledged(PrivateStoreWorker.DISCARD);
          assertFalse(Files.exists(site.jobs().resolve(text(result, "job"))));
          assertEquals(scenario.before(), site.readFiles(site.store()));
        });
    assertEquals(
        PrivateStoreSite.DESIGN,
        Files.readString(site.root().resolve("track.ae"), StandardCharsets.UTF_8));
  }

  @Test
  void serveCancellationDoesNotPublishTheCallbackCompanions() throws Exception {
    var site = site("serve-cancel");
    var scenario = goldenJob("cancelled-no-companions");
    site.prepare(scenario);
    withWorker(
        site,
        worker -> {
          worker.request(PrivateStoreWorker.PENDING, "result");
          worker.request(PrivateStoreWorker.CANCEL, "cancel");
          worker.awaitEnd();
          worker.assertAcknowledged(PrivateStoreWorker.CANCEL);

          var cancelled = worker.response(PrivateStoreWorker.PENDING);
          verifyResult(site, scenario, cancelled, "solution");
          assertFalse(Files.exists(site.jobs().resolve(text(cancelled, "job"))));
          assertTrue(Files.exists(site.controls().resolve("verified")));
          assertEquals(scenario.before(), site.readFiles(site.store()));
        });
    assertJobsRemoved(site);
  }

  /// The test speaks only the worker/front handshake; the worker, result projector and ledger are
  /// real.
  private static void withWorker(PrivateStoreSite site, WorkerRun run) throws Exception {
    String property = PrivateStoreSite.CONTROLS_PROPERTY;
    String prior = System.setProperty(property, site.controls().toString());
    try (var ledger = JobLedger.open(site.root());
        var worker = new PrivateStoreWorker(site, ledger)) {
      worker.start();
      Path entered = site.controls().resolve("entered");
      boolean ready = CallbackMarker.await(entered, worker::isIdle);
      if (!ready && worker.isIdle()) worker.awaitIdle();
      assertTrue(ready, "serve did not start the solver");
      run.exercise(worker);
    } finally {
      if (prior == null) System.clearProperty(property);
      else System.setProperty(property, prior);
    }
  }

  /// Interacts with a registered worker job while its callback is paused.
  @FunctionalInterface
  private interface WorkerRun {
    void exercise(PrivateStoreWorker worker) throws Exception;
  }

  private static void assertJobsRemoved(PrivateStoreSite site) throws IOException {
    try (var jobs = Files.list(site.jobs())) {
      assertEquals(
          List.of(), jobs.toList(), "session left a staging directory or an ownership file");
    }
  }

  private static void applyProposal(PrivateStoreSite site, Path solution, JsonObject result)
      throws IOException {
    applyProposal(site, solution, result, SolverStoreConformanceTest::syncFile);
  }

  /// The test client holds the site lock through preflight, disk writes and any in-process
  /// rollback. Crash recovery is not performed by the Engine or modeled by this helper.
  private static void applyProposal(
      PrivateStoreSite site, Path solution, JsonObject result, FileSync sync) throws IOException {
    applyProposal(site, solution, result, new DesignView("", JsonNull.NULL), sync);
  }

  static Checkpoint applyProposal(
      PrivateStoreSite site, Path solution, JsonObject result, DesignView view, FileSync sync)
      throws IOException {
    return applyProposal(site, solution, OfferEnvelope.serve(result), view, sync);
  }

  static Checkpoint applyProposal(
      PrivateStoreSite site, Path solution, OfferEnvelope result, DesignView view, FileSync sync)
      throws IOException {
    Path lockPath = site.root().resolve(".ae/solver-store-accept.lock");
    requireNoLinks(site.root(), lockPath);
    try (var channel =
            FileChannel.open(
                lockPath,
                StandardOpenOption.CREATE,
                StandardOpenOption.WRITE,
                LinkOption.NOFOLLOW_LINKS);
        var lock = channel.lock()) {
      requireOffer(readFor("pending_journal", view.recovery()), "pending_journal");
      assertTrue(lock.isValid());
      var offer =
          readFor(
              "unsupported",
              () -> OfferDecoder.decode(site.root(), view.operations().read(result)));
      var proposal = preflight(site, solution, offer, view);
      Path staging =
          readFor(
              "staged_modified", () -> Files.createTempDirectory(lockPath.getParent(), "accept-"));
      try {
        return readFor("staged_modified", () -> proposal.stage(site.root(), staging))
            .apply(site, sync);
      } finally {
        CaseFiles.delete(staging);
      }
    }
  }

  /// Validates job ownership, the current inputs and exact paths before trusting any staged bytes.
  private static BoundProposal preflight(
      PrivateStoreSite site, Path solution, CanonicalOffer decoded, DesignView view)
      throws IOException {
    var offer = decoded.identity();
    requireOffer(!readFor("retired", view.retired()).contains(offer), "retired");
    requireOffer(!decoded.traversal(), "invalid_source");
    var proposal = readFor("invalid_source", () -> bindProposal(site, solution, offer));
    var file = offer.solved();
    var version = readFor("version_modified", view.version());
    requireOffer(Objects.equals(version, file.version()), "version_modified");
    var designPrint = file.designFingerprint();
    var diskPrint =
        readFor("design_modified", () -> fileFingerprint(site.root().resolve(file.design())));
    requireOffer(diskPrint.equals(designPrint), "design_modified");
    if (version != null) {
      var buffer = readFor("buffer_modified", view.buffer()).getBytes(StandardCharsets.UTF_8);
      requireOffer(Fingerprint.of(buffer).text().equals(designPrint), "buffer_modified");
    }

    Path data = proposal.solved().destination();
    var previous =
        readFor(
            "destination_modified",
            () ->
                Files.notExists(data, LinkOption.NOFOLLOW_LINKS)
                    ? null
                    : Fingerprint.of(reservedBytes(site.root(), data)).text());
    requireOffer(Objects.equals(previous, file.previousFingerprint()), "destination_modified");

    if (offer.store().isPresent()) {
      var store = offer.store().orElseThrow();
      var storePrint = readFor("store_modified", () -> liveFingerprint(site));
      requireOffer(storePrint.equals(store.fingerprint()), "store_modified");
      var paired = readFor("guard_mismatch", () -> view.guards().read(store));
      requireOffer(
          designPrint.equals(paired.designFingerprint())
              && file.move().fingerprint().equals(paired.solutionFingerprint()),
          "guard_mismatch");
    }
    return proposal;
  }

  /// Binds all offered names before comparing any version or file bytes.
  private static BoundProposal bindProposal(
      PrivateStoreSite site, Path solution, CanonicalOffer.Identity offer) throws IOException {
    Path job = solution.getParent();
    requireOffer(job.getFileName().toString().equals(offer.job()), "invalid_source");
    var paths = new BoundPaths(site.root(), offer.store().isPresent());
    if (offer.store().isPresent()) {
      requireOffer(
          PrivateStoreSite.STORE.equals(offer.store().orElseThrow().directory()), "invalid_source");
      paths.directory(site.store());
    }

    Path data = solvedDestination(site);
    Path design = site.root().resolve("track.ae");
    var file = offer.solved();
    requireOffer(
        file.move().source().equals(offered(site, solution))
            && file.move().destination().equals(offered(site, data))
            && file.design().equals(offered(site, design)),
        "invalid_source");
    paths.file(design);
    paths.file(solution);
    paths.file(data);

    var companions =
        offer.store().isEmpty()
            ? List.<BoundCompanion>of()
            : bindCompanions(site, job, offer.store().orElseThrow(), paths);
    return new BoundProposal(
        new BoundCompanion(solution, data, file.move().fingerprint()), companions);
  }

  /// An offer names every file with slashes, whatever separator the system uses.
  private static String offered(PrivateStoreSite site, Path path) {
    return site.root().relativize(path).toString().replace('\\', '/');
  }

  /// Only confirmed absence permits creation. Inaccessible parents are not missing directories.
  private record BoundPaths(Path root, boolean store, Set<Path> directories) {
    BoundPaths(Path root, boolean store) {
      this(root, store, new HashSet<>());
    }

    void directory(Path path) throws IOException {
      if (!directories.add(path)) return;
      if (!path.equals(root)) directory(path.getParent());
      try {
        var attributes =
            Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        requireOffer(attributes.isDirectory(), "invalid_source");
      } catch (java.nio.file.NoSuchFileException absent) {
        if (path.equals(root)) throw absent;
        return;
      }

      List<String> reserved =
          path.equals(root)
              ? List.of("data")
              : path.equals(root.resolve("data"))
                  ? (store ? List.of("solved", "stores") : List.of("solved"))
                  : List.of();
      requireListedSpelling(path, reserved);
    }

    void file(Path path) throws IOException {
      directory(path.getParent());
      try {
        var attributes =
            Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        requireOffer(attributes.isRegularFile(), "invalid_source");
      } catch (java.nio.file.NoSuchFileException absent) {
        // Binding checks the type of an existing leaf; each guard compares its own input.
      }
    }
  }

  /// Keeps the private copies, not live job paths, for the later installation.
  private record BoundProposal(BoundCompanion solved, List<BoundCompanion> companions) {
    Acceptance stage(Path root, Path staging) throws IOException {
      var envelope = solved.copy(root, staging);
      var copies = new ArrayList<StagedMove>();
      for (var companion : companions) copies.add(companion.copy(root, staging));
      return new Acceptance(envelope, copies);
    }
  }

  /// The checked endpoints and fingerprint of one offered store file.
  private record BoundCompanion(Path source, Path destination, String fingerprint) {
    StagedMove copy(Path root, Path staging) throws IOException {
      requireNoLinks(root, source);
      requireNoLinks(root, destination);
      requireOffer(Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS), "staged_modified");
      requireOffer(
          Files.notExists(destination, LinkOption.NOFOLLOW_LINKS)
              || Files.isRegularFile(destination, LinkOption.NOFOLLOW_LINKS),
          "staged_modified");

      var copy = Files.createTempFile(staging, "artifact-", ".tmp");
      try (var input = Files.newInputStream(source, LinkOption.NOFOLLOW_LINKS)) {
        Files.copy(input, copy, StandardCopyOption.REPLACE_EXISTING);
      }
      requireOffer(fileFingerprint(copy).equals(fingerprint), "staged_modified");
      return new StagedMove(copy, destination);
    }
  }

  private static List<BoundCompanion> bindCompanions(
      PrivateStoreSite site, Path job, CanonicalOffer.Store operation, BoundPaths paths)
      throws IOException {

    var companions = new ArrayList<BoundCompanion>();
    String previous = "";
    for (var companion : operation.files()) {
      String name = companion.name();
      StoreName identity;
      try {
        identity = StoreName.parse(name);
      } catch (IllegalArgumentException invalid) {
        throw new IOException("invalid_source");
      }
      requireOffer(
          identity.owner().isEmpty() || identity.owner().orElseThrow().text().equals("rail"),
          "invalid_source");
      requireOffer(CodePointOrder.INSTANCE.compare(previous, name) < 0, "invalid_source");
      Path source = job.resolve("store").resolve(name);
      Path target = site.store().resolve(name);
      requireOffer(
          companion.move().source().equals(offered(site, source))
              && companion.move().destination().equals(offered(site, target)),
          "invalid_source");
      paths.file(source);
      paths.file(target);
      companions.add(new BoundCompanion(source, target, companion.move().fingerprint()));
      previous = name;
    }
    return companions;
  }

  /// Path lookup can succeed for the wrong spelling. Only the parent's listed names distinguish it.
  private static void requireListedSpelling(Path parent, List<String> reserved) throws IOException {
    try (var listing = Files.newDirectoryStream(parent)) {
      for (Path entry : listing) {
        String name = entry.getFileName().toString();
        for (String expected : reserved) {
          if (!name.equals(expected)
              && name.equalsIgnoreCase(expected)
              && name.chars().allMatch(c -> c < 128)) throw new IOException("invalid_source");
        }
      }
    }
  }

  /// Rejects links at any path component below the trusted test site.
  private static void requireNoLinks(Path root, Path path) throws IOException {
    Path directory = root;
    for (Path part : root.relativize(path)) {
      directory = directory.resolve(part);
      requireOffer(!Files.isSymbolicLink(directory), "invalid_source");
    }
  }

  private static void requireOffer(boolean valid, String failure) throws IOException {
    if (!valid) throw new IOException(failure);
  }

  /// A check owns its read failures, including those reported lazily by directory iterators.
  private static <T> T readFor(String refusal, Input<T> input) throws IOException {
    try {
      return input.read();
    } catch (IOException | DirectoryIteratorException | UncheckedIOException failure) {
      throw new IOException(refusal);
    }
  }

  /// Supplies one acceptance input under the shared lock.
  @FunctionalInterface
  interface Input<T> {
    T read() throws IOException;
  }

  /// Reads the operations or paired guards from the host's offer source.
  @FunctionalInterface
  interface OfferRead<T> {
    T read(T offer) throws IOException;
  }

  /// The client's effective document text and version, independent of another client's disk write.
  record DesignView(
      Input<String> buffer,
      Input<Long> version,
      Input<Set<CanonicalOffer.Identity>> retired,
      Input<Boolean> recovery,
      OfferRead<OfferEnvelope> operations,
      OfferRead<CanonicalOffer.Store> guards) {
    DesignView(
        Input<String> buffer,
        JsonValue version,
        Set<CanonicalOffer.Identity> retired,
        Input<Boolean> recovery) {
      this(
          buffer,
          () -> OfferDecoder.version(version),
          () -> retired,
          recovery,
          offer -> offer,
          offer -> offer);
    }

    private DesignView(
        String text, JsonValue version, Set<CanonicalOffer.Identity> retired, Recovery recovery) {
      this(() -> text, version, retired, () -> recovery == Recovery.COMPLETE);
    }

    DesignView(String text, JsonValue version) {
      this(text, version, java.util.Set.of(), Recovery.COMPLETE);
    }
  }

  /// The outcome supplied by the host's recovery under the shared acceptance lock.
  private enum Recovery {
    COMPLETE,
    FAILED
  }

  /// Allows a sync failure after the destination updates but before commit.
  @FunctionalInterface
  interface FileSync {
    void sync(Path installed) throws IOException;
  }

  static void syncFile(Path installed) throws IOException {
    try (var channel =
        FileChannel.open(installed, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
      channel.force(true);
    }
  }

  /// Holds a verified transaction copy rather than the original job artifact.
  private record StagedMove(Path copy, Path destination) {
    void install() throws IOException {
      Files.createDirectories(destination.getParent());
      Files.move(copy, destination, StandardCopyOption.REPLACE_EXISTING);
    }
  }

  /// Remembers the original bytes, including whether a destination did not exist.
  private record Original(Path destination, Optional<byte[]> bytes) {
    static Original of(Path root, Path path) throws IOException {
      var bytes =
          Files.notExists(path, LinkOption.NOFOLLOW_LINKS)
              ? Optional.<byte[]>empty()
              : Optional.of(org.assemblyengine.engine.language.TestSites.reservedBytes(root, path));
      return new Original(path, bytes);
    }

    void restore() throws IOException {
      if (bytes.isPresent()) Files.write(destination, bytes.orElseThrow());
      else Files.deleteIfExists(destination);
    }
  }

  /// The test transaction contains only independently staged and verified bytes.
  private record Acceptance(StagedMove solved, List<StagedMove> companions) {
    Checkpoint apply(PrivateStoreSite site, FileSync sync) throws IOException {
      var originals = new ArrayList<Original>();
      var oldData = Original.of(site.root(), solved.destination());
      originals.add(oldData);
      for (var move : companions) originals.add(Original.of(site.root(), move.destination()));
      var absentDirectories =
          Stream.concat(
                  companions.stream().map(move -> move.destination().getParent()).distinct(),
                  Stream.of(
                      site.store(),
                      site.store().getParent(),
                      solved.destination().getParent(),
                      site.root().resolve("data")))
              .distinct()
              .sorted(java.util.Comparator.comparingInt(Path::getNameCount).reversed())
              .filter(Files::notExists)
              .toList();

      var checkpoint = new Checkpoint(originals, absentDirectories);
      try {
        solved.install();
        for (var move : companions) move.install();
        sync.sync(solved.destination());
        return checkpoint;
      } catch (IOException failure) {
        checkpoint.restore(failure);
        throw failure;
      }
    }
  }

  /// The installed transaction's original destinations and the directories it created.
  record Checkpoint(List<Original> originals, List<Path> absentDirectories) {
    void undo() throws IOException {
      var failure = new IOException("undo failed");
      restore(failure);
      if (failure.getSuppressed().length != 0) throw failure;
    }

    /// Retains the initiating failure while still trying to restore every original destination.
    private void restore(IOException failure) {
      for (var original : originals) {
        try {
          original.restore();
        } catch (IOException rollbackFailure) {
          failure.addSuppressed(rollbackFailure);
        }
      }
      for (Path directory : absentDirectories) {
        try {
          Files.deleteIfExists(directory);
        } catch (IOException rollbackFailure) {
          failure.addSuppressed(rollbackFailure);
        }
      }
    }
  }

  private static Path workerSolution(PrivateStoreSite site, PrivateStoreWorker worker) {
    return site.jobs().resolve(worker.job()).resolve("solution");
  }

  private static Path solvedDestination(PrivateStoreSite site) {
    return site.assembly().resolve("data/solved/rail.answer");
  }

  /// Runs fresh compiles, observes the element digest, and compares the exact envelopes and plan
  /// bytes.
  private void planningIsUnchanged(PrivateStoreScenario.Planner planner) throws Exception {
    var site = worldSite(planner.id());
    site.installWorld();
    Files.createDirectories(site.assembly().resolve(".ae/stores/unrelated"));
    var before = planWithStore(site, planner.before());
    var after = planWithStore(site, planner.after());
    for (String observation : planner.unchanged()) {
      switch (observation) {
        case "editor snapshot identity" -> assertEquals(before.snapshot(), after.snapshot());
        case "element digest" -> assertEquals(before.digest(), after.digest());
        case "envelope" -> assertEquals(before.envelope(), after.envelope());
        case "plan" -> assertEquals(before.plan(), after.plan());
        default -> throw new AssertionError("unknown planner observation " + observation);
      }
    }

    JsonObject offer = after.result();
    worldReview(site, offer).commit();
    PrivateStoreSite.replaceFiles(site.store(), planner.before());
    Files.createDirectories(
        site.assembly().resolve(".ae/stores").resolve(PrivateStoreSite.COMPONENT));
    Files.createDirectories(site.store().resolve("deleted"));
    var accepted = terminal(CaseFiles.run(PLAN, site.root()), SUCCESS);
    assertEquals("finished", text(accepted, "event"));
    assertFalse(stringsOfFindings(accepted).contains("AE3005"), accepted.toString());
  }

  /// Records one real compile's identity, solver output and persisted plan before any store edit.
  private static Observations planWithStore(PrivateStoreSite site, Map<String, String> files)
      throws Exception {
    var expected =
        new PrivateStoreScenario.Expected(
            PrivateStoreScenario.Status.OFFERED, List.of(), Optional.of(storeFingerprint(files)));
    var scenario =
        new PrivateStoreScenario.Job(
            "planning-observation",
            files,
            Optional.empty(),
            Map.of(),
            true,
            PrivateStoreScenario.Outcome.DONE,
            expected);
    if (Files.exists(site.controls())) CaseFiles.delete(site.controls());
    site.prepare(scenario);
    var checkpoint = WorkerListFixtures.checkpoint(site.root(), PrivateStoreSite.worldInputs());
    var result = standalone(site, scenario, WORLD_SOLVE).orElseThrow();
    byte[] digest = Files.readAllBytes(site.controls().resolve("element-digest"));
    assertEquals(SHA256_BYTES, digest.length);

    Path directory = site.jobs().resolve(text(result, "job"));
    byte[] envelope = Files.readAllBytes(directory.resolve("solution"));
    var planned = terminal(CaseFiles.run(PLAN, site.root()), SUCCESS);
    Path plan = site.root().resolve(text(planned, "path"));
    var fingerprints = new TreeMap<String, String>();
    CaseFiles.read(plan)
        .forEach((name, bytes) -> fingerprints.put(name, Fingerprint.of(bytes).text()));
    assertFalse(fingerprints.isEmpty());
    CaseFiles.delete(plan);
    return new Observations(
        text(checkpoint, "id"),
        ByteBuffer.wrap(digest),
        ByteBuffer.wrap(envelope),
        fingerprints,
        result);
  }

  /// Hashes the live client-side inventory, including empty directories and binary files.
  static String liveFingerprint(PrivateStoreSite site) throws IOException {
    Path store = site.store();
    var entries = new TreeMap<String, JsonValue>(CodePointOrder.INSTANCE);
    if (!Files.notExists(store, LinkOption.NOFOLLOW_LINKS)) {
      try (var paths = Files.walk(store)) {
        for (var path : paths.filter(entry -> !entry.equals(store)).toList()) {
          var relative = store.relativize(path);
          if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
            requireOffer(relative.getNameCount() == 1, "nested store directory");
            entries.put(new Name(relative.toString()).text() + "/", JsonNull.NULL);
          } else {
            var bytes =
                org.assemblyengine.engine.language.TestSites.reservedBytes(site.root(), path);
            entries.put(
                StoreName.parse(relative.toString()).path(),
                new JsonString(Fingerprint.of(bytes).text()));
          }
        }
      } catch (IllegalArgumentException invalidName) {
        throw new IOException("store_modified");
      }
    }
    return manifest(entries);
  }

  /// The result projection is pinned to the canonical pair array, independent of its live recheck.
  private static String storeFingerprint(Map<String, String> files) {
    var entries = new TreeMap<String, JsonValue>(CodePointOrder.INSTANCE);
    files.forEach((path, bytes) -> {
      int slash = path.indexOf('/');
      if (slash >= 0) entries.put(path.substring(0, slash + 1), JsonNull.NULL);
      entries.put(
          path, new JsonString(Fingerprint.of(bytes.getBytes(StandardCharsets.UTF_8)).text()));
    });
    return manifest(entries);
  }

  /// Writes the sorted path and digest pairs as canonical JSON.
  private static String manifest(Map<String, JsonValue> entries) {
    var pairs =
        entries.entrySet().stream()
            .<JsonValue>map(
                entry -> new JsonArray(List.of(new JsonString(entry.getKey()), entry.getValue())))
            .toList();
    return Fingerprint.of(new JsonArray(pairs)).text();
  }

  /// Comparable output from a fresh compile and standalone solve of the same design.
  private record Observations(
      String snapshot,
      ByteBuffer digest,
      ByteBuffer envelope,
      Map<String, String> plan,
      JsonObject result) {}

  private static List<String> stringsOfFindings(JsonObject result) {
    return PrivateStoreScenario.values(result, "findings").stream()
        .map(value -> text(assertInstanceOf(JsonObject.class, value), "code"))
        .toList();
  }

  private PrivateStoreSite site(String name) throws IOException {
    return PrivateStoreSite.install(
        Files.createDirectory(temporary.resolve(name)), PrivateStoreSite.API_LEVEL);
  }

  private PrivateStoreSite worldSite(String name) throws IOException {
    return PrivateStoreSite.world(
        Files.createDirectory(temporary.resolve(name)), PrivateStoreSite.API_LEVEL);
  }

  /// Verify the world review independently, including its table and guard, before acceptance.
  private static StaleAcceptance.WorldReview worldReview(PrivateStoreSite site, JsonObject result)
      throws IOException {
    var node = new tools.jackson.databind.ObjectMapper().readTree(CanonicalJson.write(result));
    return StaleAcceptance.WorldReview.read(site.root(), List.of(WorldSolverFixture.offer(node)));
  }

  private static PrivateStoreScenario.Job goldenJob(String name) throws IOException {
    return PrivateStoreScenario.read().stream()
        .filter(row -> row.id().equals(name))
        .map(PrivateStoreScenario.Job.class::cast)
        .findFirst()
        .orElseThrow();
  }

  private static JsonObject terminal(CaseFiles.Run run, int status) {
    assertEquals(status, run.status(), run.printed());
    assertEquals("", run.err());
    return json(TerminalAssertions.legacy(run.out()).lines().toList().getLast());
  }

  private static void assertRefusal(JsonObject result, String reason) {
    assertEquals(JsonNull.NULL, result.members().get("edit"));
    JsonValue refusal = result.members().get("refused");
    if (refusal instanceof JsonString standalone) assertEquals(reason, standalone.value());
    else assertEquals(new JsonObject(Map.of("reason", new JsonString(reason))), refusal);
  }

  private static List<String> withWorld(List<String> args) {
    var scoped = new ArrayList<>(args);
    scoped.addAll(
        List.of("--snapshot", PrivateStoreSite.SNAPSHOT, "--registry", PrivateStoreSite.REGISTRY));
    return List.copyOf(scoped);
  }
}
