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
import org.assemblyengine.engine.core.EditorResult;
import org.assemblyengine.engine.core.MemberEdit;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/// Runs member-backed sessions through the registrar, motion constraints and canonical printer.
final class GestureHandles {
  private static final Name SHAPE = new Name("shape");

  private GestureHandles() {}

  static JsonNode run(Path site, JsonNode input) {
    if (input.has("registration")) return registration(input.path("registration"));
    var axes = new ArrayList<Axis>();
    for (char axis : input.path("axes").asString("xyz").toCharArray()) {
      axes.add(Axis.valueOf(String.valueOf(axis).toUpperCase(java.util.Locale.ROOT)));
    }
    var handle = new Handle(SHAPE, axes, input.path("snap").asLong(1000));
    var declaration =
        ToolDeclaration.handles(new Name("edit"), List.of(new Name("route")), List.of(handle));
    String type = input.path("type").asString();
    var kind = kind("route", Map.of("shape", type, "height", "INTEGER"));
    var catalog = ToolCatalogFixture.catalog(declaration, List.of(kind));
    var session = new ToolSession(catalog, catalog.tools().getFirst());
    boolean absent = input.path("absent").asBoolean();
    JsonNode points = input.path("points");
    var values = new LinkedHashMap<String, JsonValue>();
    if (!absent && !input.path("scratch").asBoolean()) {
      JsonNode value = points;
      if (type.equals("BOX")) {
        ObjectNode box = JSON.createObjectNode();
        box.set("min", points.get(0));
        box.set("max", points.get(1));
        value = box;
      }
      values.put("shape", json(value));
    }
    values.put("height", json(JSON.getNodeFactory().numberNode(7)));
    var members =
        List.of(
            Member.optional(new Member(SHAPE, Member.Type.valueOf(type))),
            new Member(new Name("height"), Member.Type.INTEGER));
    var element =
        new ElementValues(
                "fixture.gestures",
                new Name("item"),
                members,
                values,
                ByteBuffer.allocate(32),
                Map.of(),
                Map.of(),
                EditorResult.Presentation.EMPTY)
            .element(new SiteSettings(List.of(), Map.of()));
    Sessions.Answer opened =
        input.path("scratch").asBoolean()
            ? session.scratch(new Name("route"), new Name("item"))
            : session.begin(element);
    if (opened instanceof Sessions.Answer.Refused) {
      assertInstanceOf(Sessions.Answer.Refused.class, session.commit());
      return JSON.createObjectNode().put("error", "Invalid params").put("session", false);
    }
    State state = assertInstanceOf(Sessions.Answer.Stated.class, opened).state();
    String shape =
        type.equals("BOX")
            ? "{ min = " + points.path(0) + " max = " + points.path(1) + " }"
            : points.toString();
    byte[] source =
        ("route item { " + (absent ? "" : "shape = " + shape + " ") + "height = 7 }\n")
            .getBytes(StandardCharsets.UTF_8);
    ObjectNode result = JSON.createObjectNode();
    var events = result.putArray("events");
    events.add(state(state));
    var inputs = new ToolInputs(declaration, List.of());
    for (JsonNode operation : input.path("operations")) {
      String method = operation.path("method").asString();
      if (method.equals("commit")) {
        Proposal proposal =
            assertInstanceOf(Sessions.Answer.Committed.class, session.commit()).proposal();
        events.add(
            JSON.createObjectNode()
                .put("text", printed(site, source, kind, proposal))
                .put("ended", session.commit() instanceof Sessions.Answer.Refused));
        continue;
      }
      if (method.equals("pick") || method.equals("range")) {
        ToolInputs.Checked checked =
            method.equals("pick")
                ? inputs.pick(new ToolRequest.Pick("1", "targets", List.of()))
                : inputs.range(new ToolRequest.Range("1", "station", "0", "1"));
        String message = assertInstanceOf(ToolInputs.Checked.Refused.class, checked).message();
        events.add(JSON.createObjectNode().put("error", message).put("retained", true));
        continue;
      }
      int index = operation.path("index").asInt();
      ToolSession.PointOperation pointOperation =
          method.equals("insert")
              ? ToolSession.PointOperation.INSERT
              : ToolSession.PointOperation.EXISTING;
      if (!session.valid("shape", index, pointOperation)) {
        events.add(JSON.createObjectNode().put("error", "Invalid params").put("retained", true));
        continue;
      }
      JsonNode position = operation.path("position");
      Point at =
          position.isArray()
              ? new Point(
                  position.get(0).asLong(), position.get(1).asLong(), position.get(2).asLong())
              : new Point(0, 0, 0);
      Sessions.Answer answer =
          switch (method) {
            case "move" -> session.move(SHAPE, index, at).orElseGet(Sessions.Answer.Refused::new);
            case "insert" -> session.insert(SHAPE, index, at);
            case "remove" -> session.remove(SHAPE, index);
            default -> throw new AssertionError("unknown handle operation " + method);
          };
      if (answer instanceof Sessions.Answer.Refused) {
        ObjectNode refused = JSON.createObjectNode().put("retained", true);
        if (method.equals("move")) refused.put("dropped", true);
        else refused.put("error", "Invalid params");
        events.add(refused);
      } else {
        state = assertInstanceOf(Sessions.Answer.Stated.class, answer).state();
        ObjectNode event = state(state);
        if (method.equals("move")) event.put("text", printed(site, source, kind, state.proposal()));
        events.add(event);
      }
    }
    result.putArray("callbacks");
    return result;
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
      Path site, byte[] source, EditorResult.Kind kind, Proposal proposal) {
    MemberEdit printed =
        ToolPrint.proposal(
            new Engine(site),
            "route.ae",
            source,
            new ToolPrint.Target.Existing(new Place.Position("route.ae", 1, 1)),
            kind,
            proposal,
            List.of(),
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
