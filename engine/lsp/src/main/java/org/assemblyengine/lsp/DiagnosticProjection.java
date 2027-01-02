package org.assemblyengine.lsp;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.FindingCells;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorQuery;
import org.assemblyengine.engine.editor.EditorResult.Diagnostic;
import org.assemblyengine.engine.editor.Explanation;

/// Groups a compile's findings, each with its explanation, into ordered LSP diagnostic
/// notifications.
///
/// A diagnostic's `message` is the explanation's summary followed by its first next step, so a
/// client that shows only the message still tells the reader what to do. Everything else the
/// explanation holds, and the finding's own code, cause and catalog message, is in `data`, where an
/// agent reads it without parsing prose.
final class DiagnosticProjection {
  private final Function<String, String> uri;
  private final Function<Place.Position, JsonObject> range;
  private final Function<EditorQuery.Range, JsonObject> span;
  private final Stamp stamp;
  private final FixConfidence fixConfidence;

  /// Whether the client asked for confidence on tested syntax fixes.
  enum FixConfidence {
    INCLUDE,
    OMIT
  }

  /// The compile a publication belongs to.
  ///
  /// @param compile the session's sequence number of the published compile
  /// @param context the context generation the compile used
  record Stamp(int compile, int context) {}

  /// A projection for one compile, with converters for finding places and code point ranges.
  DiagnosticProjection(
      Function<String, String> uri,
      Function<Place.Position, JsonObject> range,
      Function<EditorQuery.Range, JsonObject> span,
      Stamp stamp,
      FixConfidence fixConfidence) {
    this.uri = uri;
    this.range = range;
    this.span = span;
    this.stamp = stamp;
    this.fixConfidence = fixConfidence;
  }

  /// A path and the corresponding publishDiagnostics parameters.
  record Publication(String path, JsonObject params) {}

  /// Preserves finding order within paths and clears paths missing from the new compile.
  List<Publication> project(
      List<Diagnostic> findings,
      List<Explanation> explanations,
      Map<String, Integer> versions,
      Set<String> previousPaths) {
    var groups = new TreeMap<String, List<JsonValue>>(CodePointOrder.INSTANCE);
    for (int i = 0; i < findings.size(); i++) {
      Diagnostic diagnostic = findings.get(i);
      String path = path(diagnostic.finding().place());
      groups
          .computeIfAbsent(path, _ -> new ArrayList<>())
          .add(diagnostic(diagnostic, explanations.get(i)));
    }
    var paths = new TreeSet<String>(CodePointOrder.INSTANCE);
    paths.addAll(groups.keySet());
    paths.addAll(previousPaths);

    var publications = new ArrayList<Publication>();
    for (String path : paths) {
      var params = new LinkedHashMap<String, JsonValue>();
      params.put("uri", new JsonString(uri.apply(path)));
      params.put("diagnostics", new JsonArray(groups.getOrDefault(path, List.of())));
      if (versions.containsKey(path)) {
        params.put("version", new JsonInteger(versions.get(path)));
      }
      publications.add(new Publication(path, new JsonObject(params)));
    }
    return List.copyOf(publications);
  }

  /// Projects one finding: its explained message, range, related places and structured data.
  JsonObject diagnostic(Diagnostic diagnostic, Explanation explanation) {
    Finding finding = diagnostic.finding();
    var members = new LinkedHashMap<String, JsonValue>();
    members.put("code", new JsonString(finding.code().text()));
    members.put("message", new JsonString(message(explanation)));
    members.put("source", new JsonString("ae"));
    members.put("severity", new JsonInteger(severity(diagnostic.standing())));
    members.put(
        "range",
        explanation
            .primary()
            .map(place -> span.apply(place.range()))
            .orElseGet(() -> location(finding.place())));

    List<JsonValue> related = related(explanation);
    if (!related.isEmpty()) {
      members.put("relatedInformation", new JsonArray(related));
    }
    members.put("data", data(finding, diagnostic.standing(), explanation));
    return new JsonObject(members);
  }

  /// The LSP severity of a standing: a pending finding is information, since no edit resolves it.
  private static int severity(Finding.Standing standing) {
    return switch (standing) {
      case ERROR -> 1;
      case WARNING -> 2;
      case PENDING -> 3;
    };
  }

  /// The summary, then the first next step on its own line.
  static String message(Explanation explanation) {
    if (explanation.steps().isEmpty()) return explanation.summary();
    return explanation.summary() + "\n" + explanation.steps().getFirst().text();
  }

  /// Related places, the root finding's first when this one follows from it.
  private List<JsonValue> related(Explanation explanation) {
    var related = new ArrayList<JsonValue>();
    explanation
        .root()
        .ifPresent(root -> {
          if (root.place() instanceof Place.Position position) {
            related.add(
                information(
                    position.path(),
                    range.apply(position),
                    "This is the root cause: " + root.message()));
          }
        });
    for (Explanation.Related place : explanation.related()) {
      related.add(information(place.range().path(), span.apply(place.range()), place.message()));
    }
    return related;
  }

  /// One related location and its message.
  private JsonValue information(String path, JsonObject at, String message) {
    return new JsonObject(
        Map.of(
            "location",
            new JsonObject(Map.of("uri", new JsonString(uri.apply(path)), "range", at)),
            "message",
            new JsonString(message)));
  }

  /// The finding's identity, its standing when it waits for a solve, and the explanation's evidence
  /// and guidance.
  private JsonObject data(Finding finding, Finding.Standing standing, Explanation explanation) {
    var data = new LinkedHashMap<String, JsonValue>();
    Place place = finding.place();
    data.put("cause", new JsonString(finding.cause().text()));
    data.put("member", member(finding));
    data.put("line", line(place));
    data.put("column", column(place));
    data.put(
        "name",
        finding instanceof Finding.Named named ? new JsonString(named.name()) : JsonNull.NULL);
    data.put("catalogMessage", new JsonString(finding.message()));
    explanation
        .primary()
        .ifPresent(mark -> data.put("primaryLabel", new JsonString(mark.message())));
    if (standing == Finding.Standing.PENDING) {
      data.put("standing", new JsonString(standing.text()));
    }
    data.put("cells", cells(finding.cells()));
    data.put("cellsOmitted", new JsonInteger(finding.cells().omitted()));
    data.put("category", new JsonString(explanation.category().name().toLowerCase(Locale.ROOT)));
    data.put("compile", new JsonInteger(stamp.compile()));

    data.put("context", new JsonInteger(stamp.context()));
    data.put("facts", facts(explanation));
    data.put("steps", steps(explanation));
    data.put("details", strings(explanation.details()));
    data.put("fixes", fixes(explanation));
    data.put("references", strings(explanation.references()));
    data.put("root", explanation.root().<JsonValue>map(this::root).orElse(JsonNull.NULL));
    return new JsonObject(data);
  }

  /// The cells of the world a finding is about as `[x, y, z]`, empty for a finding about none.
  private static JsonArray cells(FindingCells cells) {
    return new JsonArray(
        cells.listed().stream()
            .<JsonValue>map(at ->
                new JsonArray(
                    List.of(
                        new JsonInteger(at.x()), new JsonInteger(at.y()), new JsonInteger(at.z()))))
            .toList());
  }

  /// The evidence as an ordered list of names and values.
  private static JsonArray facts(Explanation explanation) {
    return new JsonArray(
        explanation.facts().stream()
            .<JsonValue>map(fact ->
                new JsonObject(
                    Map.of(
                        "name",
                        new JsonString(fact.name()),
                        "value",
                        new JsonString(fact.value()))))
            .toList());
  }

  /// The next steps, each with its example when it has one.
  private static JsonArray steps(Explanation explanation) {
    return new JsonArray(
        explanation.steps().stream()
            .<JsonValue>map(step -> {
              var members = new LinkedHashMap<String, JsonValue>();
              members.put("text", new JsonString(step.text()));
              step.example().ifPresent(example -> members.put("example", new JsonString(example)));
              return new JsonObject(members);
            })
            .toList());
  }

  /// The fixes by title and effect; the edits themselves arrive through `textDocument/codeAction`.
  private JsonArray fixes(Explanation explanation) {
    return new JsonArray(
        explanation.fixes().stream()
            .<JsonValue>map(fix -> {
              var members = new LinkedHashMap<>(actionData(fix).members());
              members.put("title", new JsonString(fix.title()));
              members.put("preferred", fix.preferred() ? JsonBoolean.TRUE : JsonBoolean.FALSE);
              return new JsonObject(members);
            })
            .toList());
  }

  /// Both projections share the client's opt-in and the confidence of this particular edit.
  JsonObject actionData(Explanation.Fix fix) {
    var members = new LinkedHashMap<String, JsonValue>();
    members.put("effect", new JsonString(fix.effect()));
    if (fixConfidence == FixConfidence.INCLUDE) {
      fix.sure().ifPresent(sure -> members.put("sure", new JsonString(sure)));
    }
    return new JsonObject(members);
  }

  /// The finding this one follows from, by code, cause, name and place.
  private JsonValue root(Finding root) {
    var members = new LinkedHashMap<String, JsonValue>();
    members.put("code", new JsonString(root.code().text()));
    members.put("cause", new JsonString(root.cause().text()));
    members.put(
        "name", root instanceof Finding.Named named ? new JsonString(named.name()) : JsonNull.NULL);
    members.put("uri", new JsonString(uri.apply(path(root.place()))));
    members.put("range", location(root.place()));
    return new JsonObject(members);
  }

  private static JsonArray strings(List<String> values) {
    return new JsonArray(values.stream().<JsonValue>map(JsonString::new).toList());
  }

  private JsonObject location(Place place) {
    return place instanceof Place.Position position ? range.apply(position) : zeroRange();
  }

  /// Places a finding without a file on the world header.
  static String path(Place place) {
    return switch (place) {
      case Place.None _ -> "world.ae";
      case Place.WholeFile whole -> whole.path();
      case Place.Position position -> position.path();
    };
  }

  private static JsonValue member(Finding finding) {
    return finding.code() == Code.MEMBER && finding instanceof Finding.Named named
        ? new JsonString(named.name())
        : JsonNull.NULL;
  }

  private static JsonValue line(Place place) {
    return place instanceof Place.Position position
        ? new JsonInteger(position.line())
        : JsonNull.NULL;
  }

  private static JsonValue column(Place place) {
    return place instanceof Place.Position position
        ? new JsonInteger(position.column())
        : JsonNull.NULL;
  }

  /// Positions without a source place cover the start of their document with zero width.
  private static JsonObject zeroRange() {
    var position =
        new JsonObject(Map.of("line", new JsonInteger(0), "character", new JsonInteger(0)));
    return new JsonObject(Map.of("start", position, "end", position));
  }
}
