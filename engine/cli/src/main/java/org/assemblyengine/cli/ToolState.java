package org.assemblyengine.cli;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.assemblyengine.authoring.api.Handle;
import org.assemblyengine.authoring.api.HandlePoint;
import org.assemblyengine.authoring.api.OverlayColumn;
import org.assemblyengine.authoring.api.OverlayLine;
import org.assemblyengine.authoring.api.OverlayMark;
import org.assemblyengine.authoring.api.OverlayOutline;
import org.assemblyengine.authoring.api.Point;
import org.assemblyengine.authoring.api.RangeLine;
import org.assemblyengine.authoring.api.State;
import org.assemblyengine.authoring.api.ToolRange;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.extension.api.space.Position;

/// Projects the points, marks and lines of a valid session state, points and lines in the order of
/// the tool's declaration.
final class ToolState {
  private ToolState() {}

  /// Orders each point by its declared handle and then by its index.
  static JsonArray handles(List<Handle> handles, State state) {
    return new JsonArray(
        handles.stream()
            .flatMap(handle ->
                state.handles().stream()
                    .filter(point -> point.handle().equals(handle.name()))
                    .sorted(java.util.Comparator.comparingInt(HandlePoint::index)))
            .map(ToolState::handle)
            .toList());
  }

  /// Orders each line by its declared range, whatever order the state gives them in.
  static List<RangeLine> ordered(List<ToolRange> ranges, State state) {
    return ranges.stream()
        .flatMap(range -> state.lines().stream().filter(line -> line.range().equals(range.name())))
        .toList();
  }

  /// Writes each line with its cells in the order of their stations.
  static JsonArray lines(List<RangeLine> lines) {
    return new JsonArray(
        lines.stream()
            .<JsonValue>map(line ->
                new JsonObject(
                    Map.of(
                        "range",
                        new JsonString(line.range().text()),
                        "start",
                        new JsonInteger(line.start()),
                        "cells",
                        vertices(line.cells()))))
            .toList());
  }

  /// Preserves mark and vertex order, using cell units without rescaling.
  static JsonArray overlay(State state) {
    return overlay(state.overlay());
  }

  static JsonArray overlay(List<OverlayMark> marks) {
    return new JsonArray(marks.stream().map(ToolState::mark).toList());
  }

  /// Writes exactly the fields of the selected drawing variant.
  private static JsonValue mark(OverlayMark mark) {
    return switch (mark) {
      case OverlayLine line ->
          new JsonObject(
              Map.of(
                  "type",
                  new JsonString("line"),
                  "points",
                  vertices(line.points()),
                  "style",
                  new JsonString(line.style().name().toLowerCase(Locale.ROOT))));
      case OverlayOutline outline ->
          new JsonObject(
              Map.of(
                  "type",
                  new JsonString("outline"),
                  "points",
                  vertices(outline.points()),
                  "closed",
                  outline.closed() ? JsonBoolean.TRUE : JsonBoolean.FALSE,
                  "style",
                  new JsonString(outline.style().name().toLowerCase(Locale.ROOT))));
      case OverlayColumn column ->
          new JsonObject(
              Map.of(
                  "type",
                  new JsonString("column"),
                  "x",
                  new JsonInteger(column.x()),
                  "z",
                  new JsonInteger(column.z()),
                  "fromY",
                  new JsonInteger(column.fromY()),
                  "toY",
                  new JsonInteger(column.toY()),
                  "style",
                  new JsonString(column.style().name().toLowerCase(Locale.ROOT))));
    };
  }

  /// Keeps the supplied cell coordinates and vertex order.
  private static JsonArray vertices(List<Position> positions) {
    return new JsonArray(
        positions.stream()
            .<JsonValue>map(position ->
                new JsonArray(
                    List.of(
                        new JsonInteger(position.x()),
                        new JsonInteger(position.y()),
                        new JsonInteger(position.z()))))
            .toList());
  }

  /// Projects one point and its optional absolute range.
  private static JsonValue handle(HandlePoint point) {
    JsonValue range =
        point
            .range()
            .<JsonValue>map(
                value -> new JsonArray(List.of(position(value.min()), position(value.max()))))
            .orElse(JsonNull.NULL);
    return new JsonObject(
        Map.of(
            "name",
            new JsonString(point.handle().text()),
            "index",
            new JsonInteger(point.index()),
            "position",
            position(point.position()),
            "range",
            range));
  }

  private static JsonArray position(Point point) {
    return new JsonArray(
        List.of(
            new JsonInteger(point.x()), new JsonInteger(point.y()), new JsonInteger(point.z())));
  }
}
