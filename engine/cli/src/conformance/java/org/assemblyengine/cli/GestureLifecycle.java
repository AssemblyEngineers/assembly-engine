package org.assemblyengine.cli;

import static org.assemblyengine.cli.ToolGesturesConformanceTest.JSON;
import static org.assemblyengine.cli.ToolGesturesConformanceTest.node;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import fixture.gestures.Tools;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.authoring.Sessions;
import org.assemblyengine.authoring.ToolCatalogFixture;
import org.assemblyengine.authoring.api.Axis;
import org.assemblyengine.authoring.api.Handle;
import org.assemblyengine.authoring.api.HandlePoint;
import org.assemblyengine.authoring.api.Pick;
import org.assemblyengine.authoring.api.Point;
import org.assemblyengine.authoring.api.Proposal;
import org.assemblyengine.authoring.api.Session;
import org.assemblyengine.authoring.api.State;
import org.assemblyengine.authoring.api.Tool;
import org.assemblyengine.authoring.api.ToolDeclaration;
import org.assemblyengine.authoring.api.ToolRange;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.serve.ToolFrontFixture;
import org.assemblyengine.serve.ToolQueueFixture;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/// Drives actual queue barriers, ordinary refusals and fatal callback boundaries.
final class GestureLifecycle {
  private GestureLifecycle() {}

  static JsonNode run(Path site, JsonNode input) throws Exception {
    List<String> steps = input.path("steps").valueStream().map(JsonNode::asString).toList();
    if (steps.contains("default-pick")) return defaults();
    if (steps.getFirst().startsWith("move:")) {
      ObjectNode result = JSON.createObjectNode().put("retained", true);
      var calls = result.putArray("calls");
      ToolQueueFixture.queued(steps).forEach(calls::add);
      return result;
    }
    String operation = steps.getFirst();
    String failure = steps.get(1);
    try (var worker = new WorkerGestureFixture(site)) {
      assertTrue(node(worker.begin("coded")).has("result"));
      System.clearProperty("assembly.gesture.callback");
      System.setProperty("assembly.gesture.failure", failure);
      String params =
          operation.equals("pick")
              ? "{\"session\":\"1\",\"pick\":\"targets\",\"elements\":[\"a\"]}"
              : "{\"session\":\"1\",\"range\":\"station\",\"from\":\"0\",\"to\":\"1\"}";
      assertThrows(java.io.IOException.class, () -> worker.request(operation, params));
      String observed = System.getProperty("assembly.gesture.callback", "");
      assertTrue(observed.startsWith(operation + ":"), observed);
      JsonNode stopped = node(ToolFrontFixture.failure(operation, failure.equals("bad-overlay")));
      ObjectNode result = JSON.createObjectNode();
      result.putArray("calls").add(observed.split(":", -1)[0]);
      result.put("failure", stopped.path("error").path("data").path("reason").asString());
      result.put("edit", false).put("restart", "lazy");
      return result;
    } finally {
      System.clearProperty("assembly.gesture.failure");
      System.clearProperty("assembly.gesture.callback");
    }
  }

  private static JsonNode defaults() {
    ObjectNode result = JSON.createObjectNode();
    var calls = result.putArray("calls");
    Name shape = new Name("shape");
    Session drag =
        new Tools.Base() {
          @Override
          public State state() {
            return new State(
                List.of(new HandlePoint(shape, 0, new Point(0, 0, 0), Optional.empty())),
                new Proposal(List.of()));
          }

          @Override
          public State move(Name handle, int index, Point to) {
            calls.add("move:a");
            return state();
          }
        };
    Tool tool =
        new Tool() {
          @Override
          public Session begin(Element element) {
            return drag;
          }

          @Override
          public Session scratch(Name kind, Name element) {
            return drag;
          }
        };
    var declaration =
        new ToolDeclaration(
            new Name("edit"),
            List.of(new Name("route")),
            List.of(new Handle(shape, List.of(Axis.X), 1000)),
            tool,
            List.of(new Pick(new Name("targets"), List.of(new Name("route")), 0, 2)),
            List.of(new ToolRange(new Name("station"))));
    var catalog = ToolCatalogFixture.catalog(declaration, List.of());
    var sessions = new Sessions(catalog);
    assertInstanceOf(
        Sessions.Answer.Stated.class,
        sessions.scratch(catalog.tools().getFirst(), new Name("route"), new Name("item")));
    assertInstanceOf(
        Sessions.Answer.InputRefused.class, sessions.pick(new Name("targets"), List.of()));
    calls.add("Input refused");
    assertInstanceOf(
        Sessions.Answer.InputRefused.class,
        sessions.range(new Name("station"), new Rational(0, 1), new Rational(1, 1)));
    calls.add("Input refused");
    assertInstanceOf(Sessions.Answer.Stated.class, sessions.move(shape, 0, new Point(1000, 0, 0)));
    result.put("retained", sessions.open());
    sessions.cancel();
    return result;
  }
}
