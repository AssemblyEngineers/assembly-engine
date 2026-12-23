package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Optional;
import org.assemblyengine.authoring.api.Axis;
import org.assemblyengine.authoring.api.Handle;
import org.assemblyengine.authoring.api.HandlePoint;
import org.assemblyengine.authoring.api.Point;
import org.assemblyengine.authoring.api.Proposal;
import org.assemblyengine.authoring.api.Range;
import org.assemblyengine.authoring.api.RangeLine;
import org.assemblyengine.authoring.api.State;
import org.assemblyengine.authoring.api.ToolRange;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;

/// The wire order follows the declaration rather than the session's list order.
class ToolStateTest {
  @Test
  void projectsPointsInDeclarationAndIndexOrderWithTheirRanges() {
    var first = new Name("first");
    var second = new Name("second");
    var handles =
        List.of(new Handle(first, List.of(Axis.X), 1), new Handle(second, List.of(Axis.Y), 1));
    var low = new Point(-1, 2, 3);
    var high = new Point(4, 5, 6);
    var state =
        new State(
            List.of(
                new HandlePoint(second, 0, high, Optional.empty()),
                new HandlePoint(first, 1, high, Optional.of(new Range(low, high))),
                new HandlePoint(first, 0, low, Optional.empty())),
            new Proposal(List.of()));

    JsonArray projected = ToolState.handles(handles, state);
    var points = projected.elements();
    assertEquals(
        List.of(new JsonString("first"), new JsonString("first"), new JsonString("second")),
        points.stream().map(point -> ((JsonObject) point).members().get("name")).toList());
    assertEquals(
        List.of(new JsonInteger(0), new JsonInteger(1), new JsonInteger(0)),
        points.stream().map(point -> ((JsonObject) point).members().get("index")).toList());
    assertEquals(JsonNull.NULL, ((JsonObject) points.getFirst()).members().get("range"));
    assertEquals(
        new JsonArray(
            List.of(
                new JsonArray(List.of(new JsonInteger(-1), new JsonInteger(2), new JsonInteger(3))),
                new JsonArray(
                    List.of(new JsonInteger(4), new JsonInteger(5), new JsonInteger(6))))),
        ((JsonObject) points.get(1)).members().get("range"));
  }

  @Test
  void projectsLinesInTheOrderOfTheirDeclaredRanges() {
    var station = new ToolRange(new Name("station"));
    var span = new ToolRange(new Name("span"));
    var unused = new ToolRange(new Name("unused"));
    var narrow = new RangeLine(span.name(), 0, List.of(new Position(1, 2, 3)));
    var long7 = new RangeLine(station.name(), -7, List.of(new Position(4, 5, 6)));
    var state = new State(List.of(), new Proposal(List.of()), List.of(), List.of(narrow, long7));

    var ordered = ToolState.ordered(List.of(station, unused, span), state);

    assertEquals(List.of(long7, narrow), ordered);
    var first = (JsonObject) ToolState.lines(ordered).elements().getFirst();
    assertEquals(new JsonString("station"), first.members().get("range"));
    assertEquals(new JsonInteger(-7), first.members().get("start"));
    assertEquals(
        new JsonArray(
            List.of(
                new JsonArray(
                    List.of(new JsonInteger(4), new JsonInteger(5), new JsonInteger(6))))),
        first.members().get("cells"));
  }
}
