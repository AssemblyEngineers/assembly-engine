package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import fixture.gestures.Tools;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import javax.tools.ToolProvider;
import org.assemblyengine.authoring.api.Session;
import org.assemblyengine.authoring.api.Tool;
import org.assemblyengine.authoring.api.ToolView;
import org.assemblyengine.extension.api.Name;
import tools.jackson.databind.JsonNode;

/// Compile a binary with only the two original Tool methods in scope, then link it against the
/// running API. Never load the compilation stub as the runtime interface.
final class OldToolBinary {
  private OldToolBinary() {}

  static void check(Path site, JsonNode row) throws Exception {
    assertEquals("0.2.17", row.path("api").asString());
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
    var source =
        Files.writeString(
            site.resolve("Legacy.java"),
            """
            import org.assemblyengine.authoring.api.Session;
            import org.assemblyengine.authoring.api.Tool;
            import org.assemblyengine.extension.api.Element;
            import org.assemblyengine.extension.api.Name;
            public final class Legacy implements Tool {
              private final Session session;
              public Legacy(Session session) { this.session = session; }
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
                source.toString()));
    try (var loader =
            new URLClassLoader(new URL[] {site.toUri().toURL()}, Tool.class.getClassLoader());
        var worker = new WorkerGestureFixture(Files.createDirectory(site.resolve("design")))) {
      var legacy = loader.loadClass("Legacy");
      var session = new Tools.Base();
      var tool = (Tool) legacy.getConstructor(Session.class).newInstance(session);
      var binding = worker.binding();
      var target = binding.facts().elements().getFirst();
      var element = WorkerBinding.element(binding, target).orElseThrow();
      var kind =
          binding.metadata().orElseThrow().kinds().stream()
              .filter(value -> value.name().equals(target.kind()))
              .findFirst()
              .orElseThrow();
      var view = new ToolView(WorkerToolPeers.capture(binding, target.component(), kind, target));
      assertSame(session, tool.begin(element, view));
      assertSame(
          session,
          tool.scratch(new Name("route"), new Name("new_item"), new ToolView(Optional.empty())));
      assertEquals(
          "begin " + target.name() + " scratch route new_item", legacy.getField("calls").get(tool));
    }
  }
}
