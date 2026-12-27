package org.assemblyengine.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.editor.EditorInputs;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/// Tests that a published compile reaches the publisher outside the workspace's monitor and in the
/// order compiles were published, while the client still sees the order it saw when publication
/// sent under the monitor: a compile's answers before anything later, a context change and a
/// resynchronization after every earlier compile, and no number for a compile that was not handed
/// on.
class WorkspaceTest {
  private static final Path FIXTURE =
      Path.of(System.getProperty("assembly.fixtureRoot"), "plan-directory", "one-box");

  private static final EditorContext.Selection NOTHING_STORED =
      EditorContext.start(new EditorInputs(Optional.empty(), Optional.empty()));

  @TempDir Path site;

  private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
  private final ExecutorService workers = Executors.newFixedThreadPool(2);
  // Daemon threads, so a caller that never returns fails its test without holding the JVM open.
  private final ExecutorService callers =
      Executors.newCachedThreadPool(Thread.ofPlatform().daemon().factory());
  private final List<String> events = new CopyOnWriteArrayList<>();
  private final CountDownLatch entered = new CountDownLatch(1);
  private final CountDownLatch release = new CountDownLatch(1);

  @BeforeEach
  void copySite() throws Exception {
    Files.copy(FIXTURE.resolve("site.ae"), site.resolve("site.ae"));
    Files.copy(FIXTURE.resolve("floor.ae"), site.resolve("floor.ae"));
  }

  @AfterEach
  void stopThreads() throws Exception {
    release.countDown();
    for (ExecutorService executor : List.of(timer, workers, callers)) {
      executor.shutdownNow();
      assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
    }
  }

  @Test
  void aSlowPublisherHoldsUpNeitherAChangeNorALaterCompile() throws Exception {
    try (var workspace = new Workspace(site, NOTHING_STORED, threads(), this::holdFirst)) {
      workspace.start();
      assertTrue(entered.await(10, TimeUnit.SECONDS));
      Workspace.Stage first = workspace.view().stage();
      CompletableFuture<Workspace.View> early = workspace.currentView();
      var buffer = new OpenBuffers.Buffer(1, Files.readString(site.resolve("floor.ae")));

      CompletableFuture.runAsync(() -> workspace.open("floor.ae", buffer), callers)
          .get(5, TimeUnit.SECONDS);
      awaitPublished(workspace, first);
      // The second compile's worker is free once it has published, so a delivery that skipped the
      // queue's order would reach the publisher within this pause.
      Thread.sleep(200);
      assertFalse(early.isDone(), "a request waits until its compile is delivered");
      assertEquals(List.of("publish 1 context 0"), events, "a later compile waits its turn");
      release.countDown();

      assertEquals(1, ((Workspace.Ready) early.get(10, TimeUnit.SECONDS).stage()).compile());
      var latest = workspace.current().get(10, TimeUnit.SECONDS);
      assertEquals(Map.of("floor.ae", 1), latest.versions());
      assertEquals(List.of("publish 1 context 0", "publish 2 context 0"), events);
    }
  }

  @Test
  void resynchronizingWaitsForEarlierCompilesAndTheirAnswers() throws Exception {
    try (var workspace = new Workspace(site, NOTHING_STORED, threads(), this::holdFirst)) {
      workspace.open(
          "floor.ae", new OpenBuffers.Buffer(1, Files.readString(site.resolve("floor.ae"))));
      workspace.start();
      assertTrue(entered.await(10, TimeUnit.SECONDS));
      CompletableFuture<Workspace.View> answer =
          workspace.currentView().thenApply(view -> slowly("answered", view));

      var resynchronized =
          CompletableFuture.runAsync(
              () -> {
                workspace.resynchronize();
                events.add("resynchronized");
              },
              callers);
      assertThrows(TimeoutException.class, () -> resynchronized.get(300, TimeUnit.MILLISECONDS));
      release.countDown();

      resynchronized.get(10, TimeUnit.SECONDS);
      assertTrue(answer.isDone());
      assertTrue(workspace.resynchronizing());
      assertEquals(List.of("publish 1 context 0", "answered", "resynchronized"), events);
    }
  }

  @Test
  void aResynchronizationThatRacesAPublicationWaitsForItsAnswers() throws Exception {
    racePublication("resynchronized", Workspace::resynchronize);
  }

  @Test
  void aRequestThatRacesAPublicationWaitsForItsAnswers() throws Exception {
    racePublication("asked", Workspace::resynchronizing);
  }

  /// Makes a caller that waits for published compiles deliver, then lose the processor until a
  /// compile has been published, handed on and is being answered, and requires it to act only once
  /// the answer is written.
  private void racePublication(String event, Consumer<Workspace> call) throws Exception {
    Workspace.Publisher recording =
        ready -> events.add("publish " + ready.compile() + " context " + ready.result().context());
    var answering = new CountDownLatch(1);
    var paused = new AtomicBoolean();
    try (var workspace = new Workspace(site, NOTHING_STORED, threads(), recording)) {
      workspace.open(
          "floor.ae", new OpenBuffers.Buffer(1, Files.readString(site.resolve("floor.ae"))));
      CompletableFuture<Workspace.View> answer =
          workspace
              .currentView()
              .thenApply(view -> {
                answering.countDown();
                return slowly("answered", view);
              });
      // The caller has delivered and lost the processor before the first compile publishes, and
      // takes the monitor again only once that compile has been handed on and is being answered.
      workspace.betweenDeliveryAndCheck(() -> {
        if (paused.compareAndSet(false, true)) {
          awaitQuietly(answering);
        }
      });

      var called =
          CompletableFuture.runAsync(
              () -> {
                call.accept(workspace);
                events.add(event);
              },
              callers);
      workspace.start();

      called.get(10, TimeUnit.SECONDS);
      assertTrue(answer.isDone());
      assertEquals(List.of("publish 1 context 0", "answered", event), events);
    }
  }

  @Test
  void aContextChangeFollowsEveryCompileOfTheOldContext() throws Exception {
    try (var workspace = new Workspace(site, NOTHING_STORED, threads(), this::holdFirst)) {
      workspace.start();
      assertTrue(entered.await(10, TimeUnit.SECONDS));
      var request =
          new EditorContext.Request(
              new EditorContext.Keep(), new EditorContext.Select(new DigestPrefix("0fd2")));

      var selected =
          CompletableFuture.supplyAsync(
              () -> {
                EditorContext.Selection selection = workspace.select(request);
                events.add("selected " + selection.generation());
                return selection;
              },
              callers);
      assertThrows(TimeoutException.class, () -> selected.get(300, TimeUnit.MILLISECONDS));
      release.countDown();

      assertEquals(1, selected.get(10, TimeUnit.SECONDS).generation());
      assertEquals(1, workspace.current().get(10, TimeUnit.SECONDS).context());
      assertEquals("publish 1 context 0", events.getFirst());
      assertTrue(events.indexOf("selected 1") > 0, events.toString());
      assertTrue(events.contains("publish 2 context 1"), events.toString());
    }
  }

  @Test
  void everyRequestWaitsForTheCompilesPublishedBeforeIt() throws Exception {
    try (var workspace = new Workspace(site, NOTHING_STORED, threads(), this::holdFirst)) {
      workspace.start();
      assertTrue(entered.await(10, TimeUnit.SECONDS));

      var asked = CompletableFuture.supplyAsync(workspace::resynchronizing, callers);
      assertThrows(TimeoutException.class, () -> asked.get(300, TimeUnit.MILLISECONDS));
      release.countDown();

      assertFalse(asked.get(10, TimeUnit.SECONDS));
    }
  }

  @Test
  void aPublisherFailureFailsTheRequestsOfItsCompile() throws Exception {
    Workspace.Publisher failing =
        _ -> {
          throw new IllegalStateException("the client went away");
        };
    try (var workspace = new Workspace(site, NOTHING_STORED, threads(), failing)) {
      workspace.start();

      var failure =
          assertThrows(
              ExecutionException.class, () -> workspace.current().get(10, TimeUnit.SECONDS));
      assertInstanceOf(IllegalStateException.class, failure.getCause());
      assertEquals("the client went away", failure.getCause().getMessage());
    }
  }

  @Test
  void anErrorOfThePublisherIsRaised() throws Exception {
    var error = new OutOfMemoryError("in a projection");
    var raised = new LinkedBlockingQueue<Throwable>();
    var before = Thread.getDefaultUncaughtExceptionHandler();
    Thread.setDefaultUncaughtExceptionHandler((_, thrown) -> raised.add(thrown));
    Workspace.Publisher failing =
        _ -> {
          throw error;
        };
    try (var workspace = new Workspace(site, NOTHING_STORED, threads(), failing)) {
      workspace.start();

      assertEquals(error, raised.poll(10, TimeUnit.SECONDS));
    } finally {
      Thread.setDefaultUncaughtExceptionHandler(before);
    }
  }

  @Test
  void aCompileThatIsNotHandedOnTakesNoNumberAndNoBoundSnapshot() throws Exception {
    var failed = new AtomicBoolean();
    Workspace.Publisher failingOnce =
        ready -> {
          events.add("publish " + ready.compile() + " context " + ready.result().context());
          if (failed.compareAndSet(false, true)) {
            throw new IllegalStateException("the projection failed");
          }
        };
    try (var workspace = new Workspace(site, NOTHING_STORED, threads(), failingOnce)) {
      workspace.start();
      assertThrows(ExecutionException.class, () -> workspace.current().get(10, TimeUnit.SECONDS));
      assertTrue(workspace.view().bound().isEmpty(), "the failed compile bound nothing");
      // The failed compile still counts as done with, or every later request would wait forever.
      assertFalse(
          CompletableFuture.supplyAsync(workspace::resynchronizing, callers)
              .get(10, TimeUnit.SECONDS));

      workspace.open(
          "floor.ae", new OpenBuffers.Buffer(1, Files.readString(site.resolve("floor.ae"))));
      var view = workspace.currentView().get(10, TimeUnit.SECONDS);

      assertEquals(1, ((Workspace.Ready) view.stage()).compile());
      assertTrue(view.bound().isPresent());
      assertEquals(List.of("publish 1 context 0", "publish 1 context 0"), events);
    }
  }

  @Test
  void thePublisherHearsTheEndOfACompileThatThrows() throws Exception {
    // A design longer than an array holds makes its read throw before anything is allocated, as
    // any failure inside a compile ends it, and the session goes on.
    try (var file = new RandomAccessFile(site.resolve("huge.ae").toFile(), "rw")) {
      file.setLength(3L << 30);
    }
    var publisher =
        new Workspace.Publisher() {
          @Override
          public void publish(Workspace.Ready ready) {
            events.add("publish " + ready.compile());
          }

          @Override
          public void started(Workspace.Start start) {
            events.add("started " + start.run());
          }

          @Override
          public void ended(int run) {
            events.add("ended " + run);
          }
        };

    try (var workspace = new Workspace(site, NOTHING_STORED, threads(), publisher)) {
      workspace.start();

      assertThrows(
          ExecutionException.class, () -> workspace.currentView().get(10, TimeUnit.SECONDS));
      assertEquals(List.of("started 1", "ended 1"), events);
    }
  }

  @Test
  void thePublisherHearsACompileStartAndEndAndWhatItBoundBeforeAnyRequestIsAnswered()
      throws Exception {
    var snapshots = new CopyOnWriteArrayList<BoundSnapshot>();
    var publisher =
        new Workspace.Publisher() {
          @Override
          public void publish(Workspace.Ready ready) {
            events.add("publish " + ready.compile());
          }

          @Override
          public void started(Workspace.Start start) {
            events.add("started " + start.run() + " " + start.versions() + " " + start.identity());
          }

          @Override
          public void ended(int run) {
            events.add("ended " + run);
          }

          @Override
          public void prepareBound(int compile, BoundSnapshot snapshot) {
            snapshots.add(snapshot);
            events.add("prepare " + compile + " " + snapshot.id());
          }

          @Override
          public void bound(int compile, BoundSnapshot snapshot) {
            snapshots.add(snapshot);
            events.add("bound " + compile + " " + snapshot.id());
          }
        };

    try (var workspace = new Workspace(site, NOTHING_STORED, threads(), publisher)) {
      workspace.open(
          "floor.ae", new OpenBuffers.Buffer(4, Files.readString(site.resolve("floor.ae"))));
      workspace.start();
      Workspace.View view =
          workspace
              .currentView()
              .thenApply(answered -> {
                events.add("answered");
                return answered;
              })
              .get(10, TimeUnit.SECONDS);

      String snapshot = view.bound().orElseThrow().id();
      assertSame(snapshots.getFirst(), snapshots.getLast());
      assertSame(snapshots.getFirst(), view.bound().orElseThrow());
      assertTrue(view.bound().orElseThrow().blocking().isPresent());
      assertEquals(Optional.of(1), view.bound().orElseThrow().compile());
      assertEquals(
          List.of(
              "started 1 {floor.ae=4} Optional.empty",
              "ended 1",
              "prepare 1 " + snapshot,
              "publish 1",
              "bound 1 " + snapshot,
              "answered"),
          events);
    }
  }

  @Test
  void openingChangingSavingAndClosingAKitEachStartACompileThatHoldsItsVersion() throws Exception {
    String kit = "data/wall.aekit";
    try (var workspace = new Workspace(site, NOTHING_STORED, threads(), ready -> {})) {
      workspace.open("floor.ae", floor(4));
      workspace.start();
      assertEquals(1, compile(workspace));

      workspace.open(kit, new OpenBuffers.Buffer(1, "section a {}"));
      assertEquals(2, compile(workspace));
      workspace.change(kit, new OpenBuffers.Buffer(2, "section b {}"));
      assertEquals(3, compile(workspace));
      assertEquals(
          Map.of("floor.ae", 4, kit, 2), workspace.current().get(10, TimeUnit.SECONDS).versions());
      workspace.save(kit);
      assertEquals(4, compile(workspace));

      workspace.close(kit);

      assertEquals(5, compile(workspace));
      assertEquals(Map.of("floor.ae", 4), workspace.current().get(10, TimeUnit.SECONDS).versions());
    }
  }

  @Test
  void aKitsTextCanBeTheLastAResynchronizationWaitsFor() throws Exception {
    String kit = "data/wall.aekit";
    try (var workspace = new Workspace(site, NOTHING_STORED, threads(), ready -> {})) {
      workspace.open(kit, new OpenBuffers.Buffer(1, "section a {}"));
      workspace.start();
      workspace.current().get(10, TimeUnit.SECONDS);

      workspace.resynchronize();
      assertTrue(workspace.resynchronizing());
      workspace.change(kit, new OpenBuffers.Buffer(2, "section b {}"));
      assertFalse(workspace.resynchronizing());
      assertEquals(2, compile(workspace));

      workspace.resynchronize();
      workspace.close(kit);
      assertFalse(workspace.resynchronizing());
      assertEquals(3, compile(workspace));
    }
  }

  /// The number of the compile the workspace answers from next.
  private static int compile(Workspace workspace) throws Exception {
    var view = workspace.currentView().get(10, TimeUnit.SECONDS);
    return ((Workspace.Ready) view.stage()).compile();
  }

  // Restarts and the blocked identity.

  /// A publisher that records each start with its identity, each compile handed on, and an unblock,
  /// and asks for the identity of each compile's inputs.
  private Workspace.Publisher identifying() {
    return new Workspace.Publisher() {
      @Override
      public void publish(Workspace.Ready ready) {
        events.add("publish " + ready.compile());
      }

      @Override
      public boolean identifies() {
        return true;
      }

      @Override
      public void started(Workspace.Start start) {
        events.add("started " + start.versions() + " " + start.identity().orElse("none"));
      }

      @Override
      public void unblocked() {
        events.add("unblocked");
      }
    };
  }

  private OpenBuffers.Buffer floor(int version) throws Exception {
    return new OpenBuffers.Buffer(version, Files.readString(site.resolve("floor.ae")));
  }

  @Test
  void aCompileThatIdentifiesItsInputsStartsWithTheIdentityItsBoundSnapshotHas() throws Exception {
    try (var workspace = new Workspace(site, NOTHING_STORED, threads(), identifying())) {
      workspace.open("floor.ae", floor(4));
      workspace.start();
      Workspace.View view = workspace.currentView().get(10, TimeUnit.SECONDS);

      // The inputs read before the compile, with no component loaded, give the identity that the
      // compile's own capture gives its bound snapshot.
      assertEquals("started {floor.ae=4} " + view.bound().orElseThrow().id(), events.getFirst());
    }
  }

  @ParameterizedTest
  @CsvSource({"1, 3", "7, 8"})
  void aRestoredWorkspaceNumbersAfterBothTheSeedAndItsRetainedBinding(
      int seedCompile, int nextCompile) throws Exception {
    BoundSnapshot retained;
    try (var first = new Workspace(site, NOTHING_STORED, threads(), _ -> {})) {
      first.start();
      BoundSnapshot earlier = first.currentView().get(10, TimeUnit.SECONDS).bound().orElseThrow();
      assertEquals(Optional.of(1), earlier.compile());
      first.open("floor.ae", floor(4));
      retained = first.currentView().get(10, TimeUnit.SECONDS).bound().orElseThrow();
      assertEquals(Optional.of(2), retained.compile());
      assertEquals(Map.of("floor.ae", 4), retained.versions());
      assertTrue(retained.authoring().isPresent());
      var kernel =
          retained.metadata().orElseThrow().kinds().stream()
              .filter(kind -> kind.component().equals("kernel") && kind.name().equals("cells"))
              .toList();
      assertEquals(1, kernel.size());
      assertEquals(
          List.of("box", "block", "adopt", "properties"),
          List.copyOf(kernel.getFirst().members().keySet()));
      assertEquals(Set.of("adopt", "properties"), kernel.getFirst().optional());
      assertEquals(List.of("in_place"), kernel.getFirst().choices().get("adopt"));
    }
    var context =
        new EditorContext.Selection(
            new EditorContext.Empty(),
            new EditorContext.Chosen(new DigestPrefix("abcd"), EditorContext.Origin.CLIENT),
            3);
    var seed =
        new Workspace.Seed(
            seedCompile,
            Optional.of(retained),
            Optional.empty(),
            Map.of("floor.ae", new OpenBuffers.Buffer(5, "not a design {")),
            Set.of(),
            Optional.of(context));

    try (var workspace = new Workspace(site, NOTHING_STORED, threads(), _ -> {})) {
      workspace.restore(seed);
      workspace.start();
      Workspace.View view = workspace.currentView().get(10, TimeUnit.SECONDS);

      var ready = (Workspace.Ready) view.stage();
      assertEquals(nextCompile, ready.compile());
      assertEquals(Map.of("floor.ae", 5), ready.result().versions());
      assertEquals(3, ready.result().context());
      assertEquals(context, workspace.context());
      // The seeded buffer does not parse, so the compile binds nothing and the seed's snapshot
      // stays the retained one.
      assertTrue(ready.result().result().bound().isEmpty());
      assertEquals(retained.id(), view.bound().orElseThrow().id());
      assertEquals(retained.authoring(), view.bound().orElseThrow().authoring());
      assertEquals(Optional.of(2), view.bound().orElseThrow().compile());
      assertEquals(Map.of("floor.ae", 4), view.bound().orElseThrow().versions());
    }
  }

  @Test
  void aRestoredBufferThatStillWaitsForItsTextKeepsTheFirstCompileFromRunning() throws Exception {
    var seed =
        new Workspace.Seed(
            0,
            Optional.empty(),
            Optional.empty(),
            Map.of("floor.ae", floor(1)),
            Set.of("floor.ae", "gone.ae"),
            Optional.empty());

    try (var workspace = new Workspace(site, NOTHING_STORED, threads(), identifying())) {
      workspace.restore(seed);
      workspace.start();
      CompletableFuture<Workspace.View> waiting = workspace.currentView();
      Thread.sleep(500);
      assertFalse(waiting.isDone());
      assertTrue(workspace.resynchronizing());

      workspace.change("floor.ae", floor(2));

      assertInstanceOf(Workspace.Ready.class, waiting.get(10, TimeUnit.SECONDS).stage());
      assertEquals(1, events.stream().filter(event -> event.startsWith("started")).count());
    }
  }

  @Test
  void aWorkspaceRestoredWithTheBlockedIdentityRunsNoCompileUntilAChangeGivesAnother()
      throws Exception {
    String identity;
    try (var first = new Workspace(site, NOTHING_STORED, threads(), identifying())) {
      first.open("floor.ae", floor(1));
      first.start();
      identity = first.currentView().get(10, TimeUnit.SECONDS).bound().orElseThrow().id();
    }
    events.clear();
    var seed =
        new Workspace.Seed(
            1,
            Optional.empty(),
            Optional.of(identity),
            Map.of("floor.ae", floor(1)),
            Set.of(),
            Optional.empty());

    try (var workspace = new Workspace(site, NOTHING_STORED, threads(), identifying())) {
      workspace.restore(seed);
      workspace.start();
      Workspace.View blocked = workspace.currentView().get(10, TimeUnit.SECONDS);
      var parsed = assertInstanceOf(Workspace.Blocked.class, blocked.stage()).parsed();
      assertEquals(
          Files.readString(site.resolve("floor.ae")),
          new String(parsed.sources().get("floor.ae").bytes(), StandardCharsets.UTF_8));
      assertTrue(parsed.findings().isEmpty() && parsed.metadata().isEmpty());

      // A save changes nothing a compile reads, so the inputs are still of the blocked identity.
      workspace.save("floor.ae");
      assertInstanceOf(
          Workspace.Blocked.class, workspace.currentView().get(10, TimeUnit.SECONDS).stage());
      assertEquals(List.of(), events);

      workspace.change("floor.ae", floor(2));
      var ready = workspace.currentView().get(10, TimeUnit.SECONDS);

      assertInstanceOf(Workspace.Ready.class, ready.stage());
      assertEquals("unblocked", events.getFirst());
      assertTrue(events.get(1).startsWith("started {floor.ae=2} "), events.toString());
      assertFalse(events.get(1).endsWith(identity));

      // Once unblocked, a change compiles as any change does, and unblocks nothing again.
      workspace.change("floor.ae", floor(3));
      assertInstanceOf(
          Workspace.Ready.class, workspace.currentView().get(10, TimeUnit.SECONDS).stage());
      assertEquals(1, events.stream().filter("unblocked"::equals).count(), events.toString());
    }
  }

  @Test
  void aWorkspaceIsRestoredOnlyBeforeItStarts() throws Exception {
    var seed =
        new Workspace.Seed(
            0, Optional.empty(), Optional.empty(), Map.of(), Set.of(), Optional.empty());
    try (var workspace = new Workspace(site, NOTHING_STORED, threads(), _ -> {})) {
      workspace.start();

      assertThrows(IllegalStateException.class, () -> workspace.restore(seed));
    }
  }

  private Workspace.Threads threads() {
    return new Workspace.Threads(timer, workers);
  }

  /// Records each compile handed on, and holds the first until the test releases it.
  private void holdFirst(Workspace.Ready ready) {
    events.add("publish " + ready.compile() + " context " + ready.result().context());
    if (ready.compile() == 1) {
      entered.countDown();
      try {
        assertTrue(release.await(10, TimeUnit.SECONDS));
      } catch (InterruptedException failure) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException(failure);
      }
    }
  }

  /// Waits for a latch inside a pause the workspace runs.
  private static void awaitQuietly(CountDownLatch latch) {
    try {
      assertTrue(latch.await(10, TimeUnit.SECONDS));
    } catch (InterruptedException failure) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(failure);
    }
  }

  /// Answers a request slowly, so an answer given after its compile was handed on shows as late.
  private <T> T slowly(String event, T value) {
    try {
      Thread.sleep(300);
    } catch (InterruptedException failure) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(failure);
    }
    events.add(event);
    return value;
  }

  /// Waits until a compile after the given stage's has been published, whether or not it has been
  /// handed on.
  private static void awaitPublished(Workspace workspace, Workspace.Stage earlier)
      throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (!(workspace.view().stage() instanceof Workspace.Delivering later
        && !later.equals(earlier))) {
      if (System.nanoTime() > deadline) {
        throw new TimeoutException("no later compile was published");
      }
      Thread.sleep(5);
    }
  }
}
