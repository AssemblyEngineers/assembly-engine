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
import org.assemblyengine.authoring.api.Job;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.SolverDeclaration;
import org.assemblyengine.extension.api.Name;

/// A static counter exposes a reused class loader even when the component name stays the same.
public final class Entry implements Authoring {
  private static int calls;

  @Override
  public void register(AuthoringRegistry registry) {
    register(registry, (byte) 1);
  }

  static void register(AuthoringRegistry registry, byte version) {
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
    if (element.has(mode)) exercise(job, Math.toIntExact(element.integer(mode)));
    var bytes = ByteBuffer.wrap(new byte[] {version, (byte) count});
    return new Solution(new Name("answer"), bytes, "Previous " + previous, List.of());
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
