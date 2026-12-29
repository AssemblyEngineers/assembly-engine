package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import javax.tools.ToolProvider;
import org.assemblyengine.authoring.api.SequenceInput;
import org.assemblyengine.authoring.api.Session;
import org.assemblyengine.authoring.api.Tool;
import org.assemblyengine.authoring.api.ToolInputRefused;
import org.assemblyengine.authoring.api.ToolView;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Position;
import tools.jackson.databind.JsonNode;

/// Compile a binary with only the two original Tool methods in scope, then link it against the
/// running API. Never load the compilation stub as the runtime interface.
final class OldToolBinary {
  private OldToolBinary() {}

  static void check(Path site, JsonNode row) throws Exception {
    assertEquals("0.2.17", row.path("api").asString());
    compile(site);
    try (var loader =
            new URLClassLoader(new URL[] {site.toUri().toURL()}, Tool.class.getClassLoader());
        var worker = new WorkerGestureFixture(Files.createDirectory(site.resolve("design")))) {
      var legacy = loader.loadClass("Legacy");
      var session = (Session) legacy.getConstructor().newInstance();
      var tool = (Tool) session;
      var binding = worker.binding();
      var target = binding.facts().elements().getFirst();
      var element = WorkerBinding.element(binding, target).orElseThrow();
      var kind =
          binding.metadata().orElseThrow().kinds().stream()
              .filter(value -> value.name().equals(target.kind()))
              .findFirst()
              .orElseThrow();
      var view = WorkerToolPeers.capture(binding, target.component(), kind, target);
      assertSame(session, tool.begin(element, view));
      assertSame(
          session,
          tool.scratch(new Name("route"), new Name("new_item"), new ToolView(Optional.empty())));
      var points = new SequenceInput(List.of(new Position(4, 7, 0)));
      assertSame(session.state(), session.gesture(points, List.of(0)));
      assertThrows(ToolInputRefused.class, () -> session.preview(points, List.of(0)));
      assertEquals(
          "begin " + target.name() + " scratch route new_item gesture",
          legacy.getField("calls").get(tool));
    }
  }

  /// Compiles both the tool and its session against the earlier interfaces.
  private static void compile(Path site) throws Exception {
    var original =
        Files.writeString(
            site.resolve("Tool.java"),
            """
            package org.assemblyengine.authoring.api;
            import org.assemblyengine.extension.api.Element;
            import org.assemblyengine.extension.api.Name;
            public interface Tool {
              Session begin(Element element);
              Session scratch(Name kind, Name element);
            }
            """);
    var oldSession = sessionInterface(site);
    var source =
        Files.writeString(
            site.resolve("Legacy.java"),
            """
            import org.assemblyengine.authoring.api.Session;
            import org.assemblyengine.authoring.api.GestureInput;
            import org.assemblyengine.authoring.api.Point;
            import org.assemblyengine.authoring.api.Proposal;
            import org.assemblyengine.authoring.api.State;
            import java.util.List;
            import org.assemblyengine.authoring.api.Tool;
            import org.assemblyengine.extension.api.Element;
            import org.assemblyengine.extension.api.Name;
            public final class Legacy implements Tool, Session {
              public Legacy() { this.session = this; }
              private final State state = new State(List.of(), new Proposal(List.of()));
              public State state() { return state; }
              public State move(Name handle, int index, Point to) { throw new AssertionError(); }
              public State insert(Name handle, int index, Point at) { throw new AssertionError(); }
              public State remove(Name handle, int index) { throw new AssertionError(); }
              public State gesture(GestureInput input) { calls += " gesture"; return state; }
              public Proposal commit() { return state.proposal(); }
              public void cancel() {}
              private final Session session;
              public String calls = "";
              public Session begin(Element element) {
                calls += "begin " + element.name().text();
                return session;
              }
              public Session scratch(Name kind, Name element) {
                calls += " scratch " + kind.text() + " " + element.text();
                return session;
              }
            }
            """);
    assertEquals(
        0,
        ToolProvider.getSystemJavaCompiler()
            .run(
                null,
                null,
                null,
                "-proc:none",
                "-classpath",
                System.getProperty("java.class.path"),
                "-d",
                site.toString(),
                original.toString(),
                oldSession.toString(),
                source.toString()));
  }

  /// The release check can supply the exact earlier source. The standalone fixture needs only the
  /// descriptors that the compiled implementation must satisfy.
  private static Path sessionInterface(Path site) throws Exception {
    var baseline = System.getenv("AE_OLD_SESSION");
    if (baseline != null) {
      var source = Path.of(baseline);
      System.out.println("Compiling against " + source);
      return source;
    }
    return Files.writeString(
        site.resolve("Session.java"),
        """
        package org.assemblyengine.authoring.api;
        import org.assemblyengine.extension.api.Name;
        public interface Session {
          State state();
          State move(Name handle, int index, Point to);
          State insert(Name handle, int index, Point at);
          State remove(Name handle, int index);
          default State gesture(GestureInput input) { throw new ToolInputRefused(); }
          Proposal commit();
          void cancel();
        }
        """);
  }
}
