package fixture.transport.authoring;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.List;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.authoring.api.Point;
import org.assemblyengine.authoring.api.Proposal;
import org.assemblyengine.authoring.api.Session;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.SolverDeclaration;
import org.assemblyengine.authoring.api.State;
import org.assemblyengine.authoring.api.Stopped;
import org.assemblyengine.authoring.api.Tool;
import org.assemblyengine.authoring.api.ToolDeclaration;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Box;

/// Observes the values supplied to a tool and a solver from their captured binding.
public final class GenerationTools implements Authoring {
  private static final int WORLD_X = 2;
  private static final int WORLD_Y = 64;
  private static final int WORLD_Z = -3;
  private static final int RELEASE_POLL_MILLIS = 10;

  @Override
  public void register(AuthoringRegistry registry) {
    registry.tool(
        new ToolDeclaration(
            new Name("inspect"), List.of(new Name("transport")), List.of(), new Inspect()));
    registry.solver(
        new SolverDeclaration(
            new Name("inspect"),
            List.of(new Name("transport")),
            (problem, job) -> {
              awaitRelease();
              if (System.getProperty("assembly.generationMode") != null) {
                var own = problem.element();
                var named = problem.named(new Name("bridge"));
                var bounds = problem.bounds();
                var protection = problem.protections().getFirst();
                String observation =
                    own.name().text()
                        + ":"
                        + own.integer(new Name("width"))
                        + ":"
                        + named.name().text()
                        + ":"
                        + named.integer(new Name("length"))
                        + ":"
                        + hex(own.dataFile(new Name("raw")))
                        + ":"
                        + hex(named.dataFile(new Name("raw")))
                        + ":"
                        + hex(own.digest())
                        + ":"
                        + hex(own.digestOf(new Name("dependency")))
                        + ":"
                        + problem
                            .setting(new Name("transport_settings"), new Name("limit"))
                            .integer()
                        + ":"
                        + box(bounds)
                        + ":"
                        + box(protection)
                        + ":"
                        + problem.world().block(WORLD_X, WORLD_Y, WORLD_Z);
                return new Solution(
                    new Name("answer"),
                    ByteBuffer.wrap(new byte[] {1, 2, 3}),
                    observation,
                    List.of());
              }
              String observation;
              try {
                var named = problem.named(new Name("bridge"));
                observation =
                    "element:" + named.name().text() + ":" + named.integer(new Name("length"));
              } catch (IllegalArgumentException failure) {
                observation = failure.getMessage();
              }
              return new Stopped(observation, List.of());
            }));
  }

  private static String box(Box box) {
    return box.min().x()
        + ","
        + box.min().y()
        + ","
        + box.min().z()
        + ";"
        + box.max().x()
        + ","
        + box.max().y()
        + ","
        + box.max().z();
  }

  private static String hex(ByteBuffer value) {
    byte[] bytes = new byte[value.remaining()];
    value.get(bytes);
    return HexFormat.of().formatHex(bytes);
  }

  /// Holds the solver until the test replaces its inputs.
  private static void awaitRelease() {
    String hold = System.getProperty("assembly.generationHold");
    if (hold == null) return;
    Path path = Path.of(hold);
    try {
      Files.writeString(path.resolveSibling("generation-waiting"), "waiting");
      while (Files.exists(path)) Thread.sleep(RELEASE_POLL_MILLIS);
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    } catch (InterruptedException failure) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(failure);
    }
  }

  /// Records the exact callback bytes and digests.
  public static final class Inspect implements Tool, Session {
    @Override
    public Session begin(Element element) {
      awaitRelease();
      String value =
          hex(element.dataFile(new Name("raw")))
              + "\n"
              + hex(element.digest())
              + "\n"
              + hex(element.digestOf(new Name("dependency")));
      try {
        Files.writeString(Path.of(System.getProperty("assembly.generationCallback")), value);
      } catch (IOException failure) {
        throw new UncheckedIOException(failure);
      }
      return this;
    }

    @Override
    public Session scratch(Name kind, Name element) {
      return this;
    }

    @Override
    public State state() {
      return new State(List.of(), new Proposal(List.of()));
    }

    @Override
    public State move(Name handle, int index, Point to) {
      return state();
    }

    @Override
    public State insert(Name handle, int index, Point at) {
      return state();
    }

    @Override
    public State remove(Name handle, int index) {
      return state();
    }

    @Override
    public Proposal commit() {
      return new Proposal(List.of());
    }

    @Override
    public void cancel() {}
  }
}
