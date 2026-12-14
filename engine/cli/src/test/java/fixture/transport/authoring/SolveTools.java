package fixture.transport.authoring;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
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
    registry.solver(
        new SolverDeclaration(
            new Name("route"),
            List.of(new Name("transport")),
            (problem, job) -> {
              if (Files.exists(Path.of("solve-progress"))) job.progress(1);
              if (Files.exists(Path.of("solve-observe"))) {
                try {
                  Files.writeString(
                      Path.of("solve-called"), Long.toString(ProcessHandle.current().pid()));
                } catch (IOException failure) {
                  throw new UncheckedIOException(failure);
                }
              }
              if (Files.exists(Path.of("solve-worker-io"))) System.exit(4);
              if (Files.exists(Path.of("solve-worker-fault"))) System.exit(3);
              if (Files.exists(Path.of("solve-diagnostics"))) {
                try (var jobs = Files.list(Path.of(".ae/jobs"))) {
                  Path directory = jobs.filter(Files::isDirectory).findFirst().orElseThrow();
                  Files.createDirectory(directory.resolve("nested"));
                  Files.writeString(directory.resolve("diagnostic.txt"), "diagnostic");
                  Files.writeString(directory.resolve("nested/trace.txt"), "trace");
                } catch (IOException failure) {
                  throw new UncheckedIOException(failure);
                }
              }
              if (Files.exists(Path.of("solve-close-input"))) {
                try {
                  System.in.close();
                  Files.writeString(Path.of("solve-input-closed"), "closed");
                  while (Files.exists(Path.of("solve-close-input")))
                    Thread.sleep(POLL_INTERVAL_MILLIS);
                  return new Stopped("closed", List.of());
                } catch (IOException failure) {
                  throw new UncheckedIOException(failure);
                } catch (InterruptedException failure) {
                  Thread.currentThread().interrupt();
                  throw new IllegalStateException(failure);
                }
              }
              if (Files.exists(Path.of("solve-world"))) {
                try {
                  return new Stopped(problem.world().block(0, 0, 0), List.of());
                } catch (IllegalStateException unknown) {
                  return new Stopped(unknown.getMessage(), List.of());
                }
              }
              if (Files.exists(Path.of("solve-read-state"))) problem.world().blockState(0, 0, 0);
              if (Files.exists(Path.of("solve-world-record"))) {
                try {
                  String value;
                  try {
                    value = problem.world().block(0, 0, 0);
                  } catch (IllegalStateException unknown) {
                    value = unknown.getMessage();
                  }
                  Files.writeString(Path.of("solve-world-value"), value);
                } catch (IOException failure) {
                  throw new UncheckedIOException(failure);
                }
              }
              if (Files.exists(Path.of("solve-extra-files"))) {
                try (var jobs = Files.list(Path.of(".ae/jobs"))) {
                  Path directory = jobs.filter(Files::isDirectory).findFirst().orElseThrow();
                  Files.createDirectory(directory.resolve("nested"));
                  Files.writeString(directory.resolve("nested/z"), "z");
                  Files.writeString(directory.resolve("a"), "a");
                } catch (IOException failure) {
                  throw new UncheckedIOException(failure);
                }
              }
              if (Files.exists(Path.of("solve-fail")))
                throw new IllegalStateException("fixture failure");
              if (Files.exists(Path.of("solve-result-collide"))) {
                try (var jobs = Files.list(Path.of(".ae/jobs"))) {
                  Path directory = jobs.filter(Files::isDirectory).findFirst().orElseThrow();
                  Files.createSymbolicLink(
                      directory.resolve("result.json"), Path.of("../../../track.ae"));
                } catch (IOException failure) {
                  throw new UncheckedIOException(failure);
                }
              }
              if (Files.exists(Path.of("solve-ignore"))) {
                try {
                  Files.writeString(Path.of("solve-waiting"), "waiting");
                  while (Files.exists(Path.of("solve-ignore"))) Thread.sleep(POLL_INTERVAL_MILLIS);
                } catch (IOException failure) {
                  throw new UncheckedIOException(failure);
                } catch (InterruptedException failure) {
                  Thread.currentThread().interrupt();
                  throw new IllegalStateException(failure);
                }
              }
              if (Files.exists(Path.of("solve-cancel"))) {
                try {
                  Path ready = Path.of("solve-waiting");
                  Path staged = Files.createFile(ready.resolveSibling("solve-waiting.tmp"));
                  // Publishing readiness must also publish the complete PID.
                  Files.writeString(
                      staged, Long.toString(ProcessHandle.current().pid()), StandardCharsets.UTF_8);
                  Files.move(staged, ready, StandardCopyOption.ATOMIC_MOVE);

                  while (!job.cancelled()) Thread.sleep(POLL_INTERVAL_MILLIS);
                  // Readers can act on creation because the acknowledgement has no payload.
                  Files.createFile(Path.of("solve-cancelled"));
                  while (Files.exists(Path.of("solve-cancel-hold")))
                    Thread.sleep(POLL_INTERVAL_MILLIS);
                  job.progress(LATE_PROGRESS_PERCENT);
                  return new Stopped("cancelled by fixture", List.of());
                } catch (IOException failure) {
                  throw new UncheckedIOException(failure);
                } catch (InterruptedException failure) {
                  Thread.currentThread().interrupt();
                  throw new IllegalStateException(failure);
                }
              }
              String hold = System.getProperty("assembly.solveFixtureHold");
              if (hold != null) {
                var path = Path.of(hold);
                try {
                  Files.writeString(path.resolveSibling("solve-waiting"), "waiting");
                  while (Files.exists(path)) Thread.sleep(POLL_INTERVAL_MILLIS);
                } catch (IOException failure) {
                  throw new UncheckedIOException(failure);
                } catch (InterruptedException failure) {
                  Thread.currentThread().interrupt();
                  throw new IllegalStateException(failure);
                }
              }
              if (System.getProperty("assembly.solveFixtureLate") != null)
                job.progress(LATE_PROGRESS_PERCENT);
              boolean solved = System.getProperty("assembly.solveFixtureResult") != null;
              if (Files.exists(Path.of("solve-collide"))) {
                try (var jobs = Files.list(Path.of(".ae/jobs"))) {
                  Path directory = jobs.filter(Files::isDirectory).findFirst().orElseThrow();
                  Files.createSymbolicLink(
                      directory.resolve("solution"), Path.of("../../../track.ae"));
                  solved = true;
                } catch (IOException failure) {
                  throw new UncheckedIOException(failure);
                }
              }
              if (!solved && Files.exists(Path.of("solve-done"))) {
                solved = true;
                System.out.print("solver stdout\n");
                System.err.print("solver stderr\n");
              }
              if (solved)
                return new Solution(
                    new Name(System.getProperty("assembly.solveFixtureMember", "answer")),
                    ByteBuffer.wrap(new byte[] {1, 2, 3}),
                    solutionSummary(problem),
                    List.of());
              return new Stopped(
                  problem.element().name().text() + ":" + problem.bounds().max().x(), List.of());
            }));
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
