package org.assemblyengine.workspace;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.editor.EditorCapture;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.Explanation;
import org.assemblyengine.workspace.CompileScheduler.CompileResult;
import org.jspecify.annotations.Nullable;

/// The protocol-free core of one editor session: its open buffers, its context, the compile of its
/// current inputs and the last bound snapshot it retains.
///
/// Every accepted change and every publication of a compile happen under one monitor, so a change
/// always invalidates an older compile before that compile can publish. What a publication tells a
/// client is handed to the [Publisher] afterwards, outside the monitor, one compile at a time and
/// in the order the compiles were published, so a compile never waits on a slow client to publish.
///
/// The client still sees the order it saw when publication sent under the monitor. A compile takes
/// its number and replaces the bound snapshot only once the publisher has handed it on, a request
/// answered from it is answered before the next compile is handed on, and whatever the client's
/// reader asks of the session first waits until every published compile has been handed on.
public final class Workspace implements AutoCloseable {
  /// Executors used for debounce and compile work.
  public record Threads(ScheduledExecutorService timer, ExecutorService workers) {}

  /// Hands a published compile on to a client, and hears when each compile runs and what a
  /// handed-on compile bound.
  @FunctionalInterface
  public interface Publisher {
    /// Tells the client about a published compile. The workspace calls it outside its monitor, for
    /// one compile at a time, in the order the compiles were published, and a request answered from
    /// the compile waits until it returns. A compile whose publisher throws takes no number.
    void publish(Ready ready);

    /// Prepares a numbered bound snapshot before its compile is handed to the client.
    default void prepareBound(int compile, BoundSnapshot snapshot) {}

    /// Hears, on the thread that runs it, that a compile starts.
    default void started(Start start) {}

    /// Whether each compile reads its inputs once more before it starts, to give [#started] their
    /// identity. A front that ends a compile run past a limit needs the identity of what it ended;
    /// without one, a compile reads its inputs once.
    default boolean identifies() {
      return false;
    }

    /// Hears, under the workspace's monitor, that an accepted change gave inputs of an identity
    /// other than the blocked one, so compiles run again.
    default void unblocked() {}

    /// Hears that a compile it heard start has returned, whether it was published or superseded.
    default void ended(int run) {}

    /// Hears that a compile handed on with this number bound the snapshot it retains, after
    /// [#publish(Ready)] and before any request is answered from it.
    default void bound(int compile, BoundSnapshot snapshot) {}
  }

  /// A compile that starts.
  ///
  /// @param run the compile's place among the compiles this workspace started, from 1
  /// @param versions the versions of the buffers it compiles
  /// @param identity the snapshot identity of its inputs when [Publisher#identifies()] asks for it
  ///   and the inputs could be read
  public record Start(int run, Map<String, Integer> versions, Optional<String> identity) {
    public Start {
      versions = Collections.unmodifiableMap(new LinkedHashMap<>(versions));
    }
  }

  /// A retained checkpoint and the current compile stage.
  public record View(Optional<BoundSnapshot> bound, Stage stage) {}

  /// The compile either awaits scheduling, is pending, is being handed on, has finished, or may not
  /// run.
  public sealed interface Stage permits Waiting, Pending, Delivering, Ready, Blocked {}

  /// No compile runs, since the current inputs are of the blocked identity: a compile of them ran
  /// past its limit. What needs no compile is answered from `parsed`, the current inputs read for a
  /// tolerant parse alone.
  public record Blocked(EditorResult parsed) implements Stage {}

  /// What a workspace that takes the place of an ended one starts from: the number of the last
  /// compile handed on, the bound snapshot retained, the identity no compile may run for, the open
  /// buffers as they were accepted, those of them that still wait for their text, and the context.
  public record Seed(
      int compiles,
      Optional<BoundSnapshot> retained,
      Optional<String> blocked,
      Map<String, OpenBuffers.Buffer> buffers,
      Set<String> awaiting,
      Optional<EditorContext.Selection> context) {
    public Seed {
      buffers = Collections.unmodifiableMap(new LinkedHashMap<>(buffers));
      awaiting = Set.copyOf(awaiting);
    }
  }

  /// Waiters resume after a new compile has been scheduled.
  record Waiting(CompletableFuture<Void> scheduled) implements Stage {}

  /// A compile for the current accepted inputs.
  record Pending(CompletableFuture<CompileResult> completion) implements Stage {}

  /// A published compile waiting for the publisher, and the view it leaves once handed on.
  record Delivering(CompletableFuture<View> answered) implements Stage {}

  /// The latest completed compile, its sequence number among published compiles, and the
  /// explanation of each of its findings in order.
  public record Ready(CompileResult result, int compile, List<Explanation> explanations)
      implements Stage {
    public Ready {
      explanations = List.copyOf(explanations);
    }
  }

  /// A published compile, the snapshot it bound if it bound one, and the future its waiters resume
  /// on once the publisher has returned.
  private record Delivery(
      CompileResult compile,
      List<Explanation> explanations,
      Optional<BoundSnapshot> bound,
      CompletableFuture<View> answered) {}

  private final Path site;
  private final Engine engine;
  private final Publisher publisher;
  private final OpenBuffers buffers = new OpenBuffers();
  private final CompileScheduler scheduler;
  private final Queue<Delivery> undelivered = new ConcurrentLinkedQueue<>();
  private final Object delivering = new Object();
  private final AtomicInteger runs = new AtomicInteger();
  private View view = new View(Optional.empty(), new Waiting(new CompletableFuture<>()));
  private Set<Path> registryJars = Set.of();
  private Set<Path> boundJars = Set.of();
  private boolean started;
  private EditorContext.Selection context;
  // The identity of inputs a compile ran past its limit with, which no compile may run for until an
  // accepted change gives inputs of another. Read and written under the monitor.
  private @Nullable String blocked;
  // Written under both the monitor and the delivery lock, so either one is enough to read them.
  private int compiles;
  private long handedOn;
  // Written under the monitor.
  private long published;
  // Runs where a caller that waits for every published compile has delivered and not yet taken
  // the monitor. A caller can lose the processor there for any length of time, and tests pause it
  // there to show that the check after it still waits for the answers being written.
  private volatile Runnable betweenDeliveryAndCheck = () -> {};

  /// Creates the Engine and compile scheduler for the site, starting from a context.
  public Workspace(
      Path site, EditorContext.Selection context, Threads threads, Publisher publisher) {
    this.site = site;
    this.context = context;
    this.publisher = publisher;
    this.engine = new Engine(site);
    this.scheduler =
        new CompileScheduler(threads.timer(), threads.workers(), 100, this::publish, this::deliver);
  }

  /// The Engine every compile and query of the session uses.
  public Engine engine() {
    return engine;
  }

  /// Takes up where an ended workspace left off, before the first compile starts: its compile
  /// numbers continue after both the seed's last compile and its retained binding. Its retained
  /// snapshot, buffers, those waiting for their text and context come from the seed. A blocked
  /// identity keeps the first compile from running when the inputs are still of that identity.
  public void restore(Seed seed) {
    synchronized (delivering) {
      synchronized (scheduler) {
        if (started) {
          throw new IllegalStateException("a workspace is restored before it starts");
        }
        // Reusing the binding's number would let a new compile claim its retained facts.
        int retainedCompile =
            seed.retained().flatMap(BoundSnapshot::compile).orElse(seed.compiles());
        compiles = Math.max(seed.compiles(), retainedCompile);
        view = new View(seed.retained(), view.stage());
        blocked = seed.blocked().orElse(null);
        seed.buffers().forEach(buffers::open);
        buffers.await(seed.awaiting());
        seed.context().ifPresent(selection -> context = selection);
      }
    }
  }

  /// Starts the first compile after the initialized notification, unless a restored buffer still
  /// waits for its text.
  public void start() {
    synchronized (scheduler) {
      if (!started) {
        started = true;
        changed();
      }
    }
  }

  /// Accepts an open overlay and invalidates the old compile in the same critical section, and
  /// tells whether it was accepted. A kit's text is held for [#buffer] alone and invalidates
  /// nothing.
  public boolean open(String path, OpenBuffers.Buffer buffer) {
    synchronized (scheduler) {
      boolean accepted = buffers.open(path, buffer);
      if (accepted && !Engine.isKit(path)) {
        changed();
      }
      return accepted;
    }
  }

  /// Accepts a newer full-text overlay and resumes after the last resynchronizing change, and tells
  /// whether it was accepted. A kit's text matters to a compile only while one waits for text,
  /// since it can be the last that was missing.
  public boolean change(String path, OpenBuffers.Buffer buffer) {
    synchronized (scheduler) {
      boolean waited = buffers.awaitingResynchronization();
      boolean accepted = buffers.change(path, buffer);
      if (accepted && (waited || !Engine.isKit(path))) {
        changed();
      }
      return accepted;
    }
  }

  /// Removes an overlay and any outstanding resynchronization requirement for it, and tells whether
  /// the path was open.
  public boolean close(String path) {
    synchronized (scheduler) {
      boolean waited = buffers.awaitingResynchronization();
      boolean accepted = buffers.close(path);
      if (accepted && (waited || !Engine.isKit(path))) {
        changed();
      }
      return accepted;
    }
  }

  /// Schedules a compile after saving an open buffer that a compile reads, without replacing its
  /// text.
  public void save(String path) {
    synchronized (scheduler) {
      if (buffers.capture().containsKey(path) && !Engine.isKit(path)) {
        changed();
      }
    }
  }

  /// The accepted open text of a path, or empty when it is not open.
  public Optional<OpenBuffers.Buffer> buffer(String path) {
    synchronized (scheduler) {
      return Optional.ofNullable(buffers.capture().get(path));
    }
  }

  /// Invalidates a compile after a relevant watched input changes.
  public void watchedChange(List<Path> paths) throws IOException {
    synchronized (scheduler) {
      boolean relevant = false;
      for (Path path : paths) {
        boolean captured = registryJars.contains(path) || boundJars.contains(path);
        relevant |= engine.editorWatchedPath(path).isPresent() || captured;
      }
      if (relevant) {
        changed();
      }
    }
  }

  /// The current context selection.
  public EditorContext.Selection context() {
    synchronized (scheduler) {
      return context;
    }
  }

  /// Accepts a context whose selectors were already resolved, invalidating the current compile in
  /// the same critical section when the selection changed, just as an edit does. The client's
  /// answer follows everything a compile of the old context tells it, and precedes the new one.
  public EditorContext.Selection select(EditorContext.Request request) {
    return settled(() -> {
      EditorContext.Selection next = context.with(request, EditorContext.Origin.CLIENT);
      if (next.generation() != context.generation()) {
        context = next;
        changed();
      }
      return context;
    });
  }

  /// Prevents publication until every open buffer has supplied fresh text. The caller tells the
  /// client to resynchronize once this returns, and nothing may be published after that until fresh
  /// text arrives, so every compile published before it, and every request answered from one, has
  /// been handed on first.
  public void resynchronize() {
    whenSettled(() -> {
      buffers.resynchronize();
      invalidate();
      if (started && !buffers.awaitingResynchronization()) {
        schedule();
      }
    });
  }

  /// Whether any open buffer still needs fresh text. The client's reader asks this before it
  /// answers any request, so the answer follows every compile published before the request.
  public boolean resynchronizing() {
    return settled(buffers::awaitingResynchronization);
  }

  /// Waits for a compile of the current accepted inputs, retrying after supersession.
  public CompletableFuture<CompileResult> current() {
    return currentView().thenApply(captured -> ((Ready) captured.stage()).result());
  }

  /// Captures a view for the same generation as the completed current compile, once the publisher
  /// has been handed that compile.
  public CompletableFuture<View> currentView() {
    synchronized (scheduler) {
      return switch (view.stage()) {
        case Ready _, Blocked _ -> CompletableFuture.completedFuture(view);
        case Delivering handing -> handing.answered();
        case Waiting waiting -> waiting.scheduled().thenCompose(_ -> currentView());
        case Pending pending -> await(pending.completion());
      };
    }
  }

  /// Returns the retained checkpoint and current stage under the same publication lock.
  public View view() {
    synchronized (scheduler) {
      return view;
    }
  }

  @Override
  public void close() {
    synchronized (scheduler) {
      CompletableFuture<Void> barrier =
          view.stage() instanceof Waiting waiting ? waiting.scheduled() : new CompletableFuture<>();
      view = new View(view.bound(), new Waiting(barrier));
      scheduler.close();
      barrier.completeExceptionally(new CancellationException("the editor session closed"));
    }
  }

  /// Reattaches waiters when a newer generation cancels the compile they awaited, and otherwise
  /// reads the view the finished compile left.
  private CompletableFuture<View> await(CompletableFuture<CompileResult> completion) {
    return completion
        .thenCompose(_ -> currentView())
        .exceptionallyCompose(failure ->
            completion.isCancelled() ? currentView() : CompletableFuture.failedFuture(failure));
  }

  /// Invalidates every accepted change, deferring compilation while text is missing.
  private void changed() {
    if (!started || buffers.awaitingResynchronization()) {
      invalidate();
    } else {
      schedule();
    }
  }

  /// Moves waiters to a barrier before cancelling work that may complete synchronously.
  private void invalidate() {
    CompletableFuture<Void> barrier =
        view.stage() instanceof Waiting waiting ? waiting.scheduled() : new CompletableFuture<>();
    view = new View(view.bound(), new Waiting(barrier));
    scheduler.invalidate();
  }

  /// Captures exact buffer versions and bytes before scheduling a replacement compile.
  private void schedule() {
    CompletableFuture<Void> barrier =
        view.stage() instanceof Waiting waiting ? waiting.scheduled() : new CompletableFuture<>();
    view = new View(view.bound(), new Waiting(barrier));
    Map<String, OpenBuffers.Buffer> captured = buffers.capture();
    var bytes = new LinkedHashMap<String, byte[]>();
    var versions = new LinkedHashMap<String, Integer>();
    captured.forEach((path, buffer) -> {
      // A compile reads a kit from disk, so its open text has no version of a compile.
      if (Engine.isKit(path)) return;
      bytes.put(path, buffer.text().getBytes(StandardCharsets.UTF_8));
      versions.put(path, buffer.version());
    });
    EditorContext.Selection selection = context;
    if (blocked != null) {
      Optional<EditorCapture> capture = capture(selection, bytes);
      if (capture.isPresent()
          && SnapshotId.of(capture.orElseThrow().inputs(), versions).equals(blocked)) {
        scheduler.invalidate();
        view = new View(view.bound(), new Blocked(capture.orElseThrow().parsed()));
        barrier.complete(null);
        return;
      }
      // Inputs that cannot be read are no proof of the blocked identity, and a compile of them
      // fails on the same read before any component's code runs.
      blocked = null;
      publisher.unblocked();
    }
    var completion =
        scheduler.schedule(() -> {
          int run = runs.incrementAndGet();
          Optional<String> identity =
              publisher.identifies()
                  ? capture(selection, bytes).map(read -> SnapshotId.of(read.inputs(), versions))
                  : Optional.empty();
          publisher.started(new Start(run, versions, identity));
          try {
            EditorResult result = engine.compileForEditor(selection.inputs(), bytes);
            return new CompileResult(result, versions, selection.generation());
          } finally {
            publisher.ended(run);
          }
        });
    view = new View(view.bound(), new Pending(completion));
    barrier.complete(null);
  }

  /// Reads the inputs of a compile of these buffers without running one, or empty when they cannot
  /// be read.
  private Optional<EditorCapture> capture(
      EditorContext.Selection selection, Map<String, byte[]> bytes) {
    try {
      return Optional.of(engine.captureForEditor(selection.inputs(), bytes));
    } catch (EngineIoException _) {
      return Optional.empty();
    }
  }

  /// Captures a current compile's bound checkpoint and explanations and queues it for the
  /// publisher.
  private void publish(CompileResult compile) {
    EditorResult result = compile.result();
    registryJars = jarPaths(result.registryInputs());
    if (result.bound().isPresent()) {
      boundJars = jarPaths(result.bound().orElseThrow().inputs());
    }
    Optional<BoundSnapshot> bound =
        result
            .bound()
            .map(value ->
                BoundSnapshot.capture(
                        value,
                        compile.versions(),
                        result.sources(),
                        result.metadata().orElseThrow())
                    .reporting(result.blocking()));
    List<Explanation> explanations = engine.editorExplanations(result);

    var answered = new CompletableFuture<View>();
    published++;
    undelivered.add(new Delivery(compile, explanations, bound, answered));
    view = new View(view.bound(), new Delivering(answered));
  }

  /// Hands every queued compile to the publisher in the order it was published, and answers the
  /// requests waiting on each before the next is handed on, all under the delivery lock, so a
  /// caller that holds the lock next sees every earlier compile and its answers written.
  private void deliver() {
    synchronized (delivering) {
      for (Delivery next = undelivered.poll(); next != null; next = undelivered.poll()) {
        try {
          Ready ready = CompletableFuture.completedFuture(next).thenApply(this::handOn).join();
          next.answered().complete(commit(next, ready));
        } catch (CompletionException failure) {
          next.answered().completeExceptionally(failure.getCause());
        } finally {
          // Counted only once its requests are answered, whether it was handed on or not, so a
          // caller that finds every compile counted under the monitor knows their answers are
          // written.
          count();
        }
      }
    }
  }

  /// Numbers a compile after the last one handed on and gives it to the publisher.
  private Ready handOn(Delivery delivery) {
    var ready =
        new Ready(delivery.compile(), Math.incrementExact(compiles), delivery.explanations());
    delivery
        .bound()
        .map(snapshot -> snapshot.numbered(ready.compile()))
        .ifPresent(snapshot -> publisher.prepareBound(ready.compile(), snapshot));
    publisher.publish(ready);
    delivery
        .bound()
        .map(snapshot -> snapshot.numbered(ready.compile()))
        .ifPresent(snapshot -> publisher.bound(ready.compile(), snapshot));
    return ready;
  }

  /// Gives a handed-on compile its number and its bound checkpoint, and returns the view its
  /// requests are answered from. The stage becomes ready only if no change has come since.
  private View commit(Delivery delivery, Ready ready) {
    synchronized (scheduler) {
      compiles = ready.compile();
      var answer =
          new View(
              delivery
                  .bound()
                  .map(snapshot -> snapshot.numbered(ready.compile()))
                  .or(() -> view.bound()),
              ready);
      // A future equals only itself, so this asks whether the stage is still this compile's.
      boolean current = view.stage().equals(new Delivering(delivery.answered()));
      view = current ? answer : new View(answer.bound(), view.stage());
      return answer;
    }
  }

  /// Counts a published compile as done with: handed on and answered, or refused by the publisher,
  /// in which case it took neither a number nor a bound checkpoint.
  private void count() {
    synchronized (scheduler) {
      handedOn++;
    }
  }

  /// Sets what runs between a waiting caller's delivery and its check, for tests.
  void betweenDeliveryAndCheck(Runnable pause) {
    betweenDeliveryAndCheck = pause;
  }

  /// Runs an action under the monitor once every published compile has been handed on, which is
  /// what the action would have waited for when publication sent under the monitor.
  private <T> T settled(Supplier<T> action) {
    while (true) {
      deliver();
      betweenDeliveryAndCheck.run();
      synchronized (scheduler) {
        if (handedOn == published) {
          return action.get();
        }
      }
    }
  }

  /// Runs an action that answers nothing under the monitor once every published compile has been
  /// handed on.
  private void whenSettled(Runnable action) {
    while (true) {
      deliver();
      betweenDeliveryAndCheck.run();
      synchronized (scheduler) {
        if (handedOn == published) {
          action.run();
          return;
        }
      }
    }
  }

  /// Retains the identities captured by the current registry and bound checkpoint.
  private Set<Path> jarPaths(List<EditorResult.Input> inputs) {
    var paths = new LinkedHashSet<Path>();
    for (EditorResult.Input input : inputs) {
      if (input.kind().equals("jar")) {
        Path path =
            input.path().startsWith("file:")
                ? Path.of(URI.create(input.path()))
                : site.resolve(input.path());
        paths.add(path.toAbsolutePath().normalize());
      }
    }
    return Set.copyOf(paths);
  }
}
