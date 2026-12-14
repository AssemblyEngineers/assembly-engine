package fixture.infrastructure.authoring;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.authoring.api.Job;
import org.assemblyengine.authoring.api.Outcome;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.SolverDeclaration;
import org.assemblyengine.authoring.api.Stopped;
import org.assemblyengine.authoring.api.StoreFile;
import org.assemblyengine.authoring.api.StoreName;
import org.assemblyengine.extension.api.Name;

/// Solves a transport element from another component and probes the worker's pinned store.
public final class PrivateStoreTools implements Authoring {
  private static final int POLL_MILLIS = 10;
  private static final int WAIT_ATTEMPTS = 3000;
  private static final int MAX_NAME_LENGTH = 128;

  @Override
  public void register(AuthoringRegistry registry) {
    registry.solver(
        new SolverDeclaration(new Name("route"), List.of(new Name("transport")), this::solve));
  }

  /// Waits until the test has had a chance to change the disk before asking for the capture.
  private Outcome solve(Problem problem, Job job) {
    Path controls =
        Path.of(System.getProperty("assembly.privateStoreFixture", ".ae/private-store-probe"));
    try {
      Files.createFile(controls.resolve("entered"));
      awaitRelease(controls, job);
      String probe = Files.readString(controls.resolve("reads"), StandardCharsets.UTF_8);
      switch (probe) {
        case "none" -> {}
        case "all" -> verifyCapture(controls, problem);
        case "names_only" ->
            require(
                problem.storeNames().equals(names(controls.resolve("expected"))),
                "wrong captured names");
        case "missing_file_only" ->
            require(problem.storeFile(StoreName.parse("new")).isEmpty(), "not captured as absent");
        default -> throw new AssertionError("unknown fixture probe: " + probe);
      }

      var digest = problem.element().digest();
      byte[] bytes = new byte[digest.remaining()];
      digest.get(bytes);
      Files.write(controls.resolve("element-digest"), bytes);
      Files.createFile(controls.resolve("verified"));

      String outcome = Files.readString(controls.resolve("outcome"), StandardCharsets.UTF_8);
      return switch (outcome) {
        case "stopped" -> new Stopped("store probe stopped", List.of());
        case "failed" -> throw new IllegalStateException("store probe failed");
        case "done", "cancelled" -> solution(controls);
        default -> throw new AssertionError("unknown fixture outcome: " + outcome);
      };
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    }
  }

  /// Exits the barrier on either explicit release or the real cancellation signal.
  private static void awaitRelease(Path controls, Job job) {
    for (int attempt = 0; attempt < WAIT_ATTEMPTS; attempt++) {
      if (job.cancelled() || Files.exists(controls.resolve("release"))) return;
      try {
        Thread.sleep(POLL_MILLIS);
      } catch (InterruptedException failure) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException("store probe interrupted", failure);
      }
    }
    throw new AssertionError("store probe was not released");
  }

  /// Checks names, bytes and negative lookups after the live store may already have changed.
  private static void verifyCapture(Path controls, Problem problem) throws IOException {
    Path expected = controls.resolve("expected");
    var names = names(expected);
    require(problem.storeNames().equals(names), "wrong captured names");
    rejects(
        UnsupportedOperationException.class,
        () -> problem.storeNames().add(StoreName.parse("extra")));
    for (StoreName name : names)
      verifyFile(problem, name, Files.readAllBytes(expected.resolve(name.path())));
    var missing = StoreName.parse("new");
    if (!names.contains(missing))
      require(problem.storeFile(missing).isEmpty(), "not captured as absent");

    String tooLong = "a".repeat(MAX_NAME_LENGTH + 1);
    for (String invalid :
        List.of("../ground", "region/deeper/file", "/ground", "region\\file", tooLong)) {
      rejects(IllegalArgumentException.class, () -> StoreName.parse(invalid));
    }
    rejects(NullPointerException.class, () -> problem.storeFile(null));
  }

  private static List<StoreName> names(Path directory) throws IOException {
    try (var entries = Files.walk(directory)) {
      return entries
          .filter(Files::isRegularFile)
          .map(directory::relativize)
          .map(Path::toString)
          .sorted()
          .map(StoreName::parse)
          .toList();
    }
  }

  /// Reads two independent views and checks the raw bytes against the pre-capture contents.
  private static void verifyFile(Problem problem, StoreName name, byte[] expected) {
    var first = problem.storeFile(name).orElseThrow();
    var second = problem.storeFile(name).orElseThrow();
    require(first.isReadOnly() && second.isReadOnly(), "store read must be read-only");
    require(
        first.position() == 0 && first.equals(ByteBuffer.wrap(expected)), "wrong bytes: " + name);
    first.position(first.limit());
    require(
        second.position() == 0 && second.equals(ByteBuffer.wrap(expected)),
        "shared buffer position");
  }

  /// Returns the exact proposed companion bytes, deliberately without sorting their names.
  private static Solution solution(Path controls) throws IOException {
    Path writes = controls.resolve("writes");
    var files = new ArrayList<StoreFile>();
    for (StoreName name : names(writes).reversed()) {
      files.add(
          new StoreFile(name, ByteBuffer.wrap(Files.readAllBytes(writes.resolve(name.path())))));
    }
    var payload = ByteBuffer.wrap(new byte[] {1, 2, 3});
    var answer = new Name("answer");
    return new Solution(answer, payload, "store probe done", List.of(), files);
  }

  private static void require(boolean condition, String message) {
    if (!condition) throw new AssertionError(message);
  }

  /// Checks API refusals without loading test libraries into an authoring part.
  private static void rejects(Class<? extends RuntimeException> type, Runnable attempt) {
    try {
      attempt.run();
    } catch (RuntimeException failure) {
      if (type.isInstance(failure)) return;
      throw failure;
    }
    throw new AssertionError("expected " + type.getName());
  }
}
