package fixture.reuse.authoring;

import java.io.PrintWriter;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.CompletableFuture;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.authoring.api.DesignEdit;
import org.assemblyengine.authoring.api.Edit;
import org.assemblyengine.authoring.api.Job;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.SolverDeclaration;
import org.assemblyengine.authoring.api.StoreFile;
import org.assemblyengine.authoring.api.StoreName;
import org.assemblyengine.extension.api.Name;

/// A static counter exposes a reused class loader even when the component name stays the same.
public final class Entry implements Authoring {
  private static int calls;

  @Override
  public void register(AuthoringRegistry registry) {
    register(registry, (byte) 1);
  }

  static void register(AuthoringRegistry registry, byte version) {
    fixture.reuse.engine.Entry.checkFresh();
    String site = System.getProperty("user.dir");
    if (System.setProperty("assembly.reuse.fixture", site) != null) {
      throw new IllegalStateException("the previous registration left a property behind");
    }
    registry.solver(
        new SolverDeclaration(
            new Name("check"),
            List.of(new Name("item")),
            (problem, job) -> solve(problem, job, version)));
  }

  private static Solution solve(Problem problem, Job job, byte version) {
    int count = ++calls;
    String previous = System.setProperty("assembly.reuse.last", problem.element().name().text());
    CompletableFuture.runAsync(() -> System.out.println("joined " + count)).join();
    System.out.println("direct " + count);
    if (version == 2) {
      System.out.println("registered " + System.getProperty("assembly.reuse.fixture"));
      System.out.println("solved " + System.getProperty("user.dir"));
    }
    job.progress(count);
    var element = problem.element();
    var mode = new Name("mode");
    var bytes = ByteBuffer.wrap(new byte[] {version, (byte) count});
    if (element.has(mode)) {
      int value = Math.toIntExact(element.integer(mode));
      if (value >= 9) return overlay(problem, bytes, value);
      exercise(job, value);
    }
    return new Solution(new Name("answer"), bytes, "Previous " + previous, List.of());
  }

  /// The first offer stages a store and optionally edits the design. The second job tries to mutate
  /// both inputs, and the third must still see the first offer.
  private static Solution overlay(Problem problem, ByteBuffer bytes, int mode) {
    var answer = new Name("answer");
    var shared = StoreName.parse("shared");
    if (mode == 9 || mode == 12) {
      var store = new StoreFile(shared, ByteBuffer.wrap(new byte[] {7}));
      List<DesignEdit> edits =
          mode == 9
              ? List.of(new DesignEdit.Members(List.of(new Edit(new Name("mode"), "12"))))
              : List.of();
      return new Solution(answer, bytes, "source", List.of(), List.of(store), edits);
    }
    var source = problem.named(problem.element().element(new Name("source")));
    var proposal = source.dataFile(answer);
    var store = problem.storeFile(shared).orElseThrow();
    if (proposal.get(0) != 1
        || proposal.get(1) != 1
        || store.get(0) != 7
        || source.integer(new Name("mode")) != 12)
      throw new IllegalStateException("changed proposal");
    if (mode == 10) {
      try {
        problem.storeNames().clear();
        throw new IllegalStateException("mutable store names");
      } catch (UnsupportedOperationException expected) {
        // A solver can move its own cursor but cannot change the captured bytes.
      }
      mutate(proposal);
      mutate(store);
    }
    return new Solution(answer, bytes, "checked", List.of());
  }

  private static void mutate(ByteBuffer bytes) {
    bytes.position(bytes.limit());
    try {
      bytes.put(0, (byte) 0);
      throw new IllegalStateException("mutable input");
    } catch (java.nio.ReadOnlyBufferException expected) {
      // The buffer is read-only, and its cursor belongs only to this call.
    }
  }

  /// Waits only in the disposable worker. The host interrupts or ends it after progress.
  private static void exercise(Job job, int mode) {
    switch (mode) {
      case 1 -> throw new IllegalStateException("fixture failure");
      case 2 -> {
        while (!job.cancelled()) Thread.onSpinWait();
      }
      case 3 -> {
        while (true) Thread.onSpinWait();
      }
      case 4 -> {
        // The test launches this worker with a 64 MiB heap.
        var bytes = new byte[128 * 1024 * 1024];
        throw new IllegalStateException("unexpected heap capacity " + bytes.length);
      }
      case 5 -> System.out.print((char) 0xd800);
      case 6 -> new PrintWriter(System.err, false, StandardCharsets.UTF_8).close();
      case 7 -> {
        Locale.setDefault(Locale.JAPAN);
        Locale.setDefault(Locale.Category.DISPLAY, Locale.GERMANY);
        Locale.setDefault(Locale.Category.FORMAT, Locale.FRANCE);
        TimeZone.setDefault(TimeZone.getTimeZone("Pacific/Marquesas"));
      }
      case 8 ->
          System.out.println(
              "settings "
                  + Locale.getDefault().toLanguageTag()
                  + " "
                  + Locale.getDefault(Locale.Category.DISPLAY).toLanguageTag()
                  + " "
                  + Locale.getDefault(Locale.Category.FORMAT).toLanguageTag()
                  + " "
                  + TimeZone.getDefault().getID());
      default -> throw new IllegalArgumentException("unknown mode");
    }
  }
}
