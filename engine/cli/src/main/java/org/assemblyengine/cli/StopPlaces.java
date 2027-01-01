package org.assemblyengine.cli;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.assemblyengine.authoring.JobEnd;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.FindingContext;
import org.assemblyengine.engine.editor.EditorQuery;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.Explanation;
import org.assemblyengine.serve.ToolBinding;

/// Only checked stops have locations. Send the worker's evidence alongside the report so a staged
/// solve and a live job both refer to the exact binding the solver saw.
final class StopPlaces {
  /// Only the private command reply needs the captured text for excerpts.
  enum Destination {
    STANDALONE,
    LIVE
  }

  private StopPlaces() {}

  /// Include only files with located stops in the standalone worker's private reply.
  static void add(
      Map<String, JsonValue> response, JobEnd end, ToolBinding binding, Destination destination) {
    if (!(end instanceof JobEnd.Stopped stopped)) return;
    var stops = stopped.outcome().stops();
    var elements = new LinkedHashMap<String, EditorResult.Element>();
    for (var element : binding.facts().elements()) {
      elements.put(WorkerBinding.local(element.name()), element);
    }
    var files = new LinkedHashMap<String, byte[]>();
    var marked = new LinkedHashMap<Integer, EditorQuery.ValuePlace>();
    for (int i = 0; i < stops.size(); i++) {
      var stop = stops.get(i);
      if (stop.subject().isEmpty()) continue;
      var subject = stop.subject().orElseThrow();
      var element = Objects.requireNonNull(elements.get(subject.element().text()));
      var member = element.members().get(subject.member().text());
      if (member != null) {
        marked.put(
            i,
            new EditorQuery.ValuePlace(
                member, subject.row(), subject.field().map(name -> name.text())));
        files.computeIfAbsent(
            member.start().path(),
            path -> Objects.requireNonNull(binding.sources().get(path)).bytes());
      }
    }
    if (files.isEmpty()) return;
    var context = new FindingContext(FindingContext.sources(files));
    var hashes = new LinkedHashMap<String, String>();
    var links = new ArrayList<JsonValue>();
    for (var entry : marked.entrySet()) {
      var range = context.value(entry.getValue());
      if (range.isEmpty()) continue;
      var place = range.orElseThrow();
      String path = place.path();
      String hash =
          hashes.computeIfAbsent(
              path, file -> Fingerprint.of(Objects.requireNonNull(files.get(file))).digits());
      links.add(
          new JsonObject(
              Map.of(
                  "index", new JsonInteger(entry.getKey()),
                  "path", new JsonString(path),
                  "start", TerminalJson.position(context.position(path, place.start())),
                  "end", TerminalJson.position(context.position(path, place.end())),
                  "hash", new JsonString(hash))));
    }
    if (links.isEmpty()) return;
    response.put("stopPlaces", new JsonArray(links));
    if (destination == Destination.STANDALONE) {
      // A command may have captured other bytes before this worker, or before a staged edit.
      var texts = new LinkedHashMap<String, JsonValue>();
      hashes
          .keySet()
          .forEach(path ->
              texts.put(
                  path,
                  new JsonString(
                      new String(
                          Objects.requireNonNull(files.get(path)), StandardCharsets.UTF_8))));
      response.put("stopSources", new JsonObject(texts));
    }
  }

  /// The private reply carries just the sources needed to render the marked stops.
  record Captured(FindingContext context, List<Explanation.Related> places) {}

  /// Join each mark to its reason using the unchanged report index.
  static Optional<Captured> read(JsonObject response, JsonObject result) {
    if (!(response.members().get("stopPlaces") instanceof JsonArray array)
        || !(response.members().get("stopSources") instanceof JsonObject sources)) {
      return Optional.empty();
    }
    var files = new LinkedHashMap<String, byte[]>();
    sources
        .members()
        .forEach((path, value) ->
            files.put(path, ((JsonString) value).value().getBytes(StandardCharsets.UTF_8)));
    var context = new FindingContext(FindingContext.sources(files));
    var report = (JsonObject) Objects.requireNonNull(result.members().get("report"));
    var stops = ((JsonArray) Objects.requireNonNull(report.members().get("stops"))).elements();
    var places = new ArrayList<Explanation.Related>();
    for (var value : array.elements()) {
      var link = ((JsonObject) value).members();
      int index = number(Objects.requireNonNull(link.get("index")));
      String path = ((JsonString) Objects.requireNonNull(link.get("path"))).value();
      var range =
          new EditorQuery.Range(
              path,
              offset(context, path, Objects.requireNonNull(link.get("start"))),
              offset(context, path, Objects.requireNonNull(link.get("end"))));
      var stop = (JsonObject) stops.get(index);
      places.add(
          new Explanation.Related(
              range, ((JsonString) Objects.requireNonNull(stop.members().get("reason"))).value()));
    }
    return Optional.of(new Captured(context, List.copyOf(places)));
  }

  private static int offset(FindingContext context, String path, JsonValue value) {
    var pair = ((JsonArray) value).elements();
    return context.offset(path, number(pair.getFirst()), number(pair.getLast()));
  }

  private static int number(JsonValue value) {
    return Math.toIntExact(((JsonInteger) value).value());
  }
}
