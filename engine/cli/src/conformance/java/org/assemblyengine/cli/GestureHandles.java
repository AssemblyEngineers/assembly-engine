package org.assemblyengine.cli;

import static org.assemblyengine.cli.ToolGesturesConformanceTest.JSON;
import static org.assemblyengine.cli.ToolGesturesConformanceTest.node;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.authoring.ElementValues;
import org.assemblyengine.authoring.Sessions;
import org.assemblyengine.authoring.SiteSettings;
import org.assemblyengine.authoring.ToolCatalogFixture;
import org.assemblyengine.authoring.api.Axis;
import org.assemblyengine.authoring.api.Handle;
import org.assemblyengine.authoring.api.Point;
import org.assemblyengine.authoring.api.Proposal;
import org.assemblyengine.authoring.api.State;
import org.assemblyengine.authoring.api.ToolDeclaration;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.MemberEdit;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/// Runs member-backed sessions through the registrar, motion constraints and canonical printer.
final class GestureHandles {
  private static final Name SHAPE = new Name("shape");
  private static final Name HEIGHT = new Name("height");
  private static final Name ROUTE = new Name("route");
  private static final Name ITEM = new Name("item");
  private static final String INVALID_PARAMS = "Invalid params";

  private GestureHandles() {}

  static JsonNode run(Path site, JsonNode input) {
    if (input.has("registration")) return registration(input.path("registration"));
    var shape =
        new Shape(
            Member.Type.valueOf(input.path("type").asString()),
            input.path("points"),
            input.path("absent").asBoolean());
    var declaration = declaration(input);
    var kind =
        kind(ROUTE.text(), Map.of(SHAPE.text(), shape.type().name(), HEIGHT.text(), "INTEGER"));
    var catalog = ToolCatalogFixture.catalog(declaration, List.of(kind));
    var session = new ToolSession(catalog, catalog.tools().getFirst());
    Sessions.Answer opened =
        input.path("scratch").asBoolean()
            ? session.scratch(ROUTE, ITEM)
            : session.begin(shape.element());
    if (opened instanceof Sessions.Answer.Refused) {
      assertInstanceOf(Sessions.Answer.Refused.class, session.commit());
      return JSON.createObjectNode().put("error", INVALID_PARAMS).put("session", false);
    }

    var trace =
        new HandleTrace(
            site,
            shape.source(),
            kind,
            session,
            new ToolInputs(declaration, List.of(), _ -> Optional.empty()));
    ObjectNode result = JSON.createObjectNode();
    var events = result.putArray("events");
    events.add(state(assertInstanceOf(Sessions.Answer.Stated.class, opened).state()));
    for (JsonNode operation : input.path("operations")) {
      events.add(trace.event(operation));
    }
    result.putArray("callbacks");
    return result;
  }

  private static ToolDeclaration declaration(JsonNode input) {
    var axes = new ArrayList<Axis>();
    for (char axis : input.path("axes").asString("xyz").toCharArray()) {
      axes.add(Axis.valueOf(String.valueOf(axis).toUpperCase(Locale.ROOT)));
    }
    var handle = new Handle(SHAPE, axes, input.path("snap").asLong(1000));
    return ToolDeclaration.handles(new Name("edit"), List.of(ROUTE), List.of(handle));
  }

  /// Both the bound element and the editable source represent the same initial member values.
  private record Shape(Member.Type type, JsonNode points, boolean absent) {
    private Element element() {
      var values = new LinkedHashMap<String, JsonValue>();
      if (!absent) values.put(SHAPE.text(), json(value()));
      values.put(HEIGHT.text(), json(JSON.getNodeFactory().numberNode(7)));
      return new ElementValues(
              "fixture.gestures",
              ITEM,
              List.of(
                  Member.optional(new Member(SHAPE, type)),
                  new Member(HEIGHT, Member.Type.INTEGER)),
              values,
              ByteBuffer.allocate(32),
              Map.of(),
              Map.of(),
              EditorResult.Presentation.EMPTY)
          .element(new SiteSettings(List.of(), Map.of()));
    }

    private JsonNode value() {
      if (type != Member.Type.BOX) return points;
      ObjectNode box = JSON.createObjectNode();
      box.set("min", points.get(0));
      box.set("max", points.get(1));
      return box;
    }

    private String source() {
      String shape =
          type == Member.Type.BOX
              ? "{ min = " + points.path(0) + " max = " + points.path(1) + " }"
              : points.toString();
      return "route item { " + (absent ? "" : "shape = " + shape + " ") + "height = 7 }\n";
    }
  }

  /// Keeps the same source and session for every operation in a handle fixture.
  private record HandleTrace(
      Path site, String source, EditorResult.Kind kind, ToolSession session, ToolInputs inputs) {
    private ObjectNode event(JsonNode operation) {
      String method = operation.path("method").asString();
      return switch (method) {
        case "commit" -> commit();
        case "pick" -> refusedInput(inputs.pick(new ToolRequest.Pick("1", "targets", List.of())));
        case "range" -> refusedInput(inputs.range(new ToolRequest.Range("1", "station", "0", "1")));
        default -> pointEvent(method, operation);
      };
    }

    private ObjectNode commit() {
      Proposal proposal =
          assertInstanceOf(Sessions.Answer.Committed.class, session.commit()).proposal();
      return JSON.createObjectNode()
          .put("text", printed(site, source, kind, proposal))
          .put("ended", session.commit() instanceof Sessions.Answer.Refused);
    }

    private static ObjectNode refusedInput(ToolInputs.Checked checked) {
      String message = assertInstanceOf(ToolInputs.Checked.Refused.class, checked).message();
      return JSON.createObjectNode().put("error", message).put("retained", true);
    }

    private ObjectNode pointEvent(String method, JsonNode operation) {
      int index = operation.path("index").asInt();
      var pointOperation =
          method.equals("insert")
              ? ToolSession.PointOperation.INSERT
              : ToolSession.PointOperation.EXISTING;
      if (!session.valid(SHAPE.text(), index, pointOperation)) {
        return JSON.createObjectNode().put("error", INVALID_PARAMS).put("retained", true);
      }
      Point at = point(operation.path("position"));
      Sessions.Answer answer =
          switch (method) {
            case "move" -> session.move(SHAPE, index, at).orElseGet(Sessions.Answer.Refused::new);
            case "insert" -> session.insert(SHAPE, index, at);
            case "remove" -> session.remove(SHAPE, index);
            default -> throw new AssertionError("unknown handle operation " + method);
          };
      if (answer instanceof Sessions.Answer.Refused) {
        ObjectNode refused = JSON.createObjectNode().put("retained", true);
        return method.equals("move")
            ? refused.put("dropped", true)
            : refused.put("error", INVALID_PARAMS);
      }
      State state = assertInstanceOf(Sessions.Answer.Stated.class, answer).state();
      ObjectNode event = state(state);
      if (method.equals("move")) event.put("text", printed(site, source, kind, state.proposal()));
      return event;
    }
  }

  private static Point point(JsonNode position) {
    return position.isArray()
        ? new Point(position.get(0).asLong(), position.get(1).asLong(), position.get(2).asLong())
        : new Point(0, 0, 0);
  }

  private static ObjectNode state(State state) {
    ObjectNode result = JSON.createObjectNode();
    var points = result.putArray("points");
    for (int index = 0; index < state.handles().size(); index++) {
      var point = state.handles().get(index);
      assertEquals(SHAPE, point.handle());
      assertEquals(index, point.index());
      points
          .addArray()
          .add(point.position().x())
          .add(point.position().y())
          .add(point.position().z());
    }
    result.set("overlay", node(ToolState.overlay(state)));
    return result;
  }

  private static String printed(
      Path site, String source, EditorResult.Kind kind, Proposal proposal) {
    MemberEdit printed =
        ToolPrint.proposal(
            new Engine(site),
            "route.ae",
            source.getBytes(StandardCharsets.UTF_8),
            new ToolPrint.Target.Existing(new Place.Position("route.ae", 1, 1)),
            kind,
            proposal,
            List.of(),
            Map.of(),
            Map.of());
    return assertInstanceOf(MemberEdit.Edited.class, printed).block();
  }

  private static JsonNode registration(JsonNode input) {
    var handles = new ArrayList<Handle>();
    for (Name name : ToolGesturesConformanceTest.names(input.path("handles")))
      handles.add(new Handle(name, List.of(Axis.X, Axis.Y, Axis.Z), 1000));
    var declaration =
        ToolDeclaration.handles(
            new Name("edit"), ToolGesturesConformanceTest.names(input.path("kinds")), handles);
    var kinds = new ArrayList<EditorResult.Kind>();
    for (Name name : declaration.kinds()) {
      var members = new LinkedHashMap<String, String>();
      input
          .path("members")
          .path(name.text())
          .properties()
          .forEach(entry -> members.put(entry.getKey(), entry.getValue().asString()));
      kinds.add(kind(name.text(), members));
    }
    try {
      var catalog = ToolCatalogFixture.catalog(declaration, kinds);
      return JSON.createObjectNode().put("loaded", catalog.tools().size() == 1);
    } catch (IllegalArgumentException refused) {
      return JSON.createObjectNode()
          .put("exception", refused.getClass().getSimpleName())
          .put("loaded", false);
    }
  }

  private static EditorResult.Kind kind(String name, Map<String, String> members) {
    return new EditorResult.Kind(
        "fixture.gestures",
        name,
        members,
        List.of(),
        List.of(),
        Optional.empty(),
        Set.of("shape"),
        Map.of(),
        Map.of());
  }

  private static JsonValue json(JsonNode value) {
    return assertInstanceOf(
            ReadResult.Accepted.class, CanonicalJson.readValue(JSON.writeValueAsBytes(value)))
        .value();
  }
}
