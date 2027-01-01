package fixture.transport.authoring;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardWatchEventKinds;
import java.util.List;
import java.util.function.BooleanSupplier;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.authoring.api.Job;
import org.assemblyengine.authoring.api.Outcome;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.SolverDeclaration;
import org.assemblyengine.authoring.api.Stopped;
import org.assemblyengine.extension.api.Name;

/// A solver whose declared kind is registered by the engine fixture.
public final class SolveTools implements Authoring {
  private static final int POLL_INTERVAL_MILLIS = 10;
  private static final int LATE_PROGRESS_PERCENT = 99;

  @Override
  public void register(AuthoringRegistry registry) {
    if (marked("solve-fail-registration")) throw new IllegalStateException("fixture failure");
    registry.solver(
        new SolverDeclaration(
            new Name("route"), List.of(new Name("transport")), SolveTools::solve));
  }

  // The markers can be combined. Keep early exits ahead of reads, artifacts and the final outcome.
  private static Outcome solve(Problem problem, Job job) {
    try {
      announceStart(job);
      if (marked("solve-close-input")) return closeInput();
      if (marked("solve-world")) return new Stopped(worldBlock(problem), List.of());
      observeWorld(problem);
      prepareResultFiles();
      if (marked("solve-ignore")) {
        Files.writeString(Path.of("solve-waiting"), "waiting");
        await(() -> !marked("solve-ignore"));
      }
      if (marked("solve-cancel")) return cancelled(job);
      String hold = System.getProperty("assembly.solveFixtureHold");
      if (hold != null) waitForRelease(Path.of(hold));
      else if (marked("solve-hold")) waitForRelease(Path.of("solve-hold").toAbsolutePath());
      if (System.getProperty("assembly.solveFixtureLate") != null)
        job.progress(LATE_PROGRESS_PERCENT);
      return outcome(problem);
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    } catch (InterruptedException failure) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(failure);
    }
  }

  private static void announceStart(Job job) throws IOException {
    if (marked("solve-progress")) job.progress(1);
    if (marked("solve-observe")) {
      Files.writeString(Path.of("solve-called"), Long.toString(ProcessHandle.current().pid()));
    }
    if (marked("solve-worker-io")) System.exit(4);
    if (marked("solve-worker-fault")) System.exit(3);
    if (marked("solve-diagnostics")) {
      Path directory = jobDirectory();
      Files.createDirectory(directory.resolve("nested"));
      Files.writeString(directory.resolve("diagnostic.txt"), "diagnostic");
      Files.writeString(directory.resolve("nested/trace.txt"), "trace");
    }
  }

  private static Outcome closeInput() throws IOException, InterruptedException {
    System.in.close();
    Files.writeString(Path.of("solve-input-closed"), "closed");
    await(() -> !marked("solve-close-input"));
    return new Stopped("closed", List.of());
  }

  private static String worldBlock(Problem problem) {
    try {
      return problem.world().block(0, 0, 0);
    } catch (IllegalStateException unknown) {
      return unknown.getMessage();
    }
  }

  private static void observeWorld(Problem problem) throws IOException {
    if (marked("solve-read-state")) problem.world().blockState(0, 0, 0);
    if (marked("solve-world-record")) {
      Files.writeString(Path.of("solve-world-value"), worldBlock(problem));
    }
  }

  private static void prepareResultFiles() throws IOException {
    if (marked("solve-extra-files")) {
      Path directory = jobDirectory();
      Files.createDirectory(directory.resolve("nested"));
      Files.writeString(directory.resolve("nested/z"), "z");
      Files.writeString(directory.resolve("a"), "a");
    }
    if (marked("solve-fail")) throw new IllegalStateException("fixture failure");
    if (marked("solve-result-collide")) collideWith("result.json");
  }

  private static Outcome cancelled(Job job) throws IOException, InterruptedException {
    Path ready = Path.of("solve-waiting");
    Path staged = Files.createFile(ready.resolveSibling("solve-waiting.tmp"));
    // Publishing readiness must also publish the complete PID.
    Files.writeString(staged, Long.toString(ProcessHandle.current().pid()), StandardCharsets.UTF_8);
    Files.move(staged, ready, StandardCopyOption.ATOMIC_MOVE);
    await(job::cancelled);
    // Readers can act on creation because the acknowledgement has no payload.
    Files.createFile(Path.of("solve-cancelled"));
    await(() -> !marked("solve-cancel-hold"));
    job.progress(LATE_PROGRESS_PERCENT);
    return new Stopped("cancelled by fixture", List.of());
  }

  private static void waitForRelease(Path hold) throws IOException, InterruptedException {
    try (var watcher = hold.getFileSystem().newWatchService()) {
      hold.getParent().register(watcher, StandardWatchEventKinds.ENTRY_DELETE);
      Files.writeString(hold.resolveSibling("solve-waiting"), "waiting");
      while (Files.exists(hold)) {
        var key = watcher.take();
        key.pollEvents();
        if (!key.reset())
          throw new IOException("solver hold directory vanished: " + hold.getParent());
      }
    }
  }

  // The out-of-process fixtures and Job API expose state without a notification channel.
  private static void await(BooleanSupplier ready) throws InterruptedException {
    while (!ready.getAsBoolean()) Thread.sleep(POLL_INTERVAL_MILLIS);
  }

  private static Outcome outcome(Problem problem) throws IOException {
    boolean solved = System.getProperty("assembly.solveFixtureResult") != null;
    if (marked("solve-collide")) {
      collideWith("solution");
      solved = true;
    }
    if (!solved && marked("solve-done")) {
      solved = true;
      System.out.print("solver stdout\n");
      System.err.print("solver stderr\n");
    }
    if (solved) {
      return new Solution(
          new Name(System.getProperty("assembly.solveFixtureMember", "answer")),
          ByteBuffer.wrap(new byte[] {1, 2, 3}),
          solutionSummary(problem),
          List.of());
    }
    return new Stopped(
        problem.element().name().text() + ":" + problem.bounds().max().x(), List.of());
  }

  private static boolean marked(String marker) {
    return Files.exists(Path.of(marker));
  }

  private static Path jobDirectory() throws IOException {
    Path store = Files.exists(Path.of("world.ae")) ? Path.of(".ae-world") : Path.of(".ae");
    try (var jobs = Files.list(store.resolve("jobs"))) {
      return jobs.filter(Files::isDirectory).findFirst().orElseThrow();
    }
  }

  private static void collideWith(String file) throws IOException {
    Path design = Files.exists(Path.of("world.ae")) ? Path.of("bay/track.ae") : Path.of("track.ae");
    Files.createSymbolicLink(jobDirectory().resolve(file), Path.of("../../..").resolve(design));
  }

  /// Reports whether the two segment records supplied smoothing and what values they held.
  private static String solutionSummary(Problem problem) {
    if (!Files.exists(Path.of("solve-record-fields"))) {
      return "solved:" + problem.bounds().max().x();
    }

    var segments = new Name("segments");
    var smooth = new Name("smooth");
    var first = problem.element().record(segments, 0);
    var second = problem.element().record(segments, 1);
    return first.has(smooth)
        + ":"
        + first.integer(new Name("length"))
        + ","
        + second.has(smooth)
        + ":"
        + second.integer(smooth);
  }
}
