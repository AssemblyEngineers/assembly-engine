package org.assemblyengine.cli;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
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
import org.assemblyengine.engine.core.Origin;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.core.SourceChain;
import org.assemblyengine.engine.core.SourceRange;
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
    var marked = new LinkedHashMap<Integer, Subject>();
    for (int i = 0; i < stops.size(); i++) {
      var stop = stops.get(i);
      if (stop.subject().isEmpty()) continue;
      var subject = stop.subject().orElseThrow();
      var element = Objects.requireNonNull(elements.get(subject.element().text()));
      var member = element.members().get(subject.member().text());
      if (member != null) {
        var place =
            new EditorQuery.ValuePlace(
                member, subject.row(), subject.field().map(name -> name.text()));
        marked.put(i, new Subject(place, element.origin()));
        files.computeIfAbsent(place.path(), path -> bytes(binding, path));
      }
    }
    if (files.isEmpty()) return;
    var context = new FindingContext(FindingContext.sources(files));
    var hashes = new LinkedHashMap<String, String>();
    var texts = new LinkedHashMap<String, JsonValue>();
    var links = new ArrayList<JsonValue>();
    for (var entry : marked.entrySet()) {
      var marks = marks(context, entry.getValue());
      if (marks.isEmpty()) continue;
      var primary = marks.getFirst().range();
      String path = primary.start().path();
      String hash =
          hashes.computeIfAbsent(path, file -> Fingerprint.of(bytes(binding, file)).digits());
      var link = range(primary);
      link.put("index", new JsonInteger(entry.getKey()));
      link.put("hash", new JsonString(hash));
      if (destination == Destination.STANDALONE) {
        capture(binding, marks, texts, link);
      }
      links.add(new JsonObject(link));
    }
    if (links.isEmpty()) return;
    response.put("stopPlaces", new JsonArray(links));
    if (destination == Destination.STANDALONE) {
      // A command may have captured other bytes before this worker, or before a staged edit.
      response.put("stopSources", new JsonObject(texts));
    }
  }

  private static byte[] bytes(ToolBinding binding, String path) {
    return Objects.requireNonNull(binding.sources().get(path)).bytes();
  }

  /// Only the private command reply carries the additional marks and their source excerpts.
  private static void capture(
      ToolBinding binding,
      List<Origin> marks,
      Map<String, JsonValue> texts,
      Map<String, JsonValue> link) {
    for (var mark : marks) {
      texts.computeIfAbsent(
          mark.range().start().path(),
          path -> new JsonString(new String(bytes(binding, path), StandardCharsets.UTF_8)));
    }
    var related = new ArrayList<JsonValue>();
    for (var mark : marks.subList(1, marks.size())) {
      var fields = range(mark.range());
      fields.put("message", new JsonString(mark.label()));
      related.add(new JsonObject(fields));
    }
    if (!related.isEmpty()) link.put("related", new JsonArray(related));
  }

  /// A caller's additions carry the field site. The completed owner carries its template calls.
  private record Subject(EditorQuery.ValuePlace place, Optional<SourceChain> element) {
    Optional<SourceChain> owner() {
      if (place.row().isEmpty() || place.member().rowSources().isEmpty()) return element;
      return new EditorQuery.ValuePlace(place.member(), place.row(), Optional.empty()).origin();
    }
  }

  /// Keep the solver's reason on the written row or instance. The supplying token follows its
  /// owners, before the definitions and calls. A missing field has no value to mark.
  private static List<Origin> marks(FindingContext context, Subject subject) {
    var place = subject.place();
    var chain = place.origin();
    if (chain.isPresent()) {
      var source = chain.orElseThrow();
      var sites = sites(subject, source);
      int index = 0;
      while (index < sites.size() && !sites.get(index).label().equals("Definition")) index++;
      if (index < sites.size()) {
        var marks = new ArrayList<>(sites);
        if (sites.stream().noneMatch(site -> site.range().equals(source.token()))) {
          marks.add(index, new Origin("Value", source.token()));
        }
        return marks;
      }
    }
    var value = context.value(place);
    if (value.isEmpty()) return List.of();
    var range = value.orElseThrow();
    var start = position(context, range.path(), range.start());
    var end = position(context, range.path(), range.end());
    return List.of(new Origin("Value", new SourceRange(start, end)));
  }

  /// Only inherit calls from the addressed owner. A plain sibling may share the same member.
  private static List<Origin> sites(Subject subject, SourceChain source) {
    var sites = source.origins();
    var owner = subject.owner();
    if (owner.isEmpty()) return sites;
    var combined = new LinkedHashSet<>(owner.orElseThrow().origins());
    combined.addAll(sites);
    return List.copyOf(combined);
  }

  private static Place.Position position(FindingContext context, String path, int offset) {
    var at = context.position(path, offset);
    return new Place.Position(path, at.line(), at.column());
  }

  /// Send the written range with both endpoints in the worker's position convention.
  private static Map<String, JsonValue> range(SourceRange range) {
    var fields = new LinkedHashMap<String, JsonValue>();
    fields.put("path", new JsonString(range.start().path()));
    fields.put("start", position(range.start()));
    fields.put("end", position(range.end()));
    return fields;
  }

  private static JsonArray position(Place.Position at) {
    return TerminalJson.position(new FindingContext.Position(at.line(), at.column()));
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
      var stop = (JsonObject) stops.get(index);
      places.add(related(context, link, Objects.requireNonNull(stop.members().get("reason"))));
      if (link.get("related") instanceof JsonArray related) {
        for (var mark : related.elements()) {
          var fields = ((JsonObject) mark).members();
          places.add(related(context, fields, Objects.requireNonNull(fields.get("message"))));
        }
      }
    }
    return Optional.of(new Captured(context, List.copyOf(places)));
  }

  /// Recover offsets against the same source bytes that supplied the worker's positions.
  private static Explanation.Related related(
      FindingContext context, Map<String, JsonValue> fields, JsonValue message) {
    String path = ((JsonString) Objects.requireNonNull(fields.get("path"))).value();
    var range =
        new EditorQuery.Range(
            path,
            offset(context, path, Objects.requireNonNull(fields.get("start"))),
            offset(context, path, Objects.requireNonNull(fields.get("end"))));
    return new Explanation.Related(range, ((JsonString) message).value());
  }

  private static int offset(FindingContext context, String path, JsonValue value) {
    var pair = ((JsonArray) value).elements();
    return context.offset(path, number(pair.getFirst()), number(pair.getLast()));
  }

  private static int number(JsonValue value) {
    return Math.toIntExact(((JsonInteger) value).value());
  }
}
