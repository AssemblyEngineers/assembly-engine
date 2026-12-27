package org.assemblyengine.engine.plan;

import static org.assemblyengine.engine.plan.SolverInputSites.array;
import static org.assemblyengine.engine.plan.SolverInputSites.text;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult;

/// Builds the two independent bindings of a scalar inheritance case from its design inputs.
public final class InheritanceCase {
  private static final String LOCAL = "fixture.near";
  private static final Place.Position AT = new Place.Position("design.ae", 1, 1);
  private static final EditorResult.SiteConstraints CONSTRAINTS =
      new EditorResult.SiteConstraints(new EditorResult.Box(0, 0, 0, 1, 1, 1), Map.of());
  private final Map<String, JsonValue> row;

  /// Which view the solver uses to reach the element with the optional scalar.
  public enum View {
    TARGET,
    NAMED,
    PEER
  }

  private InheritanceCase(JsonObject row) {
    this.row = row.members();
  }

  /// The fixture inventory, in file order.
  public static List<InheritanceCase> cases() throws IOException {
    var path =
        Path.of(
            System.getProperty("assembly.fixtureRoot"), "solver-peers-near", "inheritance.jsonl");
    return Files.readAllLines(path).stream()
        .map(SolverInputSites::parse)
        .map(InheritanceCase::new)
        .toList();
  }

  /// Name of the independent case.
  public String id() {
    return text(row.get("id"));
  }

  /// The foreign component is reachable only as a direct reference.
  public List<View> views() {
    return component().equals(LOCAL) ? List.of(View.values()) : List.of(View.NAMED);
  }

  /// The subject of the solve, distinct from the element read by the observer.
  public static String target(View view) {
    return view == View.TARGET ? "a" : "b";
  }

  /// Exact saved rows, with null for an absent field.
  public JsonValue saved() {
    return row.get("saved");
  }

  /// Recorded answers before and after the change, including caught refusals.
  public JsonValue answers(boolean after) {
    return array(row.get("answers")).get(after ? 1 : 0);
  }

  /// Whether this lookup alone should invalidate the old answer.
  public boolean current() {
    return text(row.get("state")).equals("current");
  }

  /// Whether the scalar belongs to an indexed record instead of the element.
  public boolean records() {
    return row.containsKey("path");
  }

  /// The requested record indexes, with repetition preserved.
  public List<Integer> reads() {
    return array(row.getOrDefault("reads", new JsonArray(List.of(new JsonInteger(0))))).stream()
        .map(index -> Math.toIntExact(((JsonInteger) index).value()))
        .toList();
  }

  private String component() {
    return text(row.getOrDefault("component", new JsonString(LOCAL)));
  }

  private String group() {
    return text(row.getOrDefault("group", new JsonString("style")));
  }

  private String type() {
    return text(row.getOrDefault("type", new JsonString("INTEGER")));
  }

  /// The changes replace just the named inputs. An explicit null removes a binding.
  private JsonValue input(boolean after, String original, String changed) {
    return row.getOrDefault(after ? changed : original, row.getOrDefault(original, JsonNull.NULL));
  }

  private List<String> words(JsonValue value) {
    return value == JsonNull.NULL
        ? List.of()
        : array(value).stream().map(SolverInputSites::text).toList();
  }

  /// Builds the declaration and values without consulting the saved rows or the expected answers.
  public EditorResult.SolvedBinding binding(boolean after, View view) {
    var kinds = new ArrayList<EditorResult.Kind>();
    var elements = new ArrayList<EditorResult.Element>();
    var groups = new ArrayList<EditorResult.Group>();
    var blocks = new ArrayList<EditorResult.Setting>();
    kinds.add(trace(after));
    elements.add(element("a", "trace", component(), values(after)));
    groups.add(settings(after));
    var written = values(input(after, "settings", "afterSettings"));
    if (!written.isEmpty())
      blocks.add(new EditorResult.Setting(group(), component(), AT, AT, written));
    if (view != View.TARGET) {
      kinds.add(reader());
      var link =
          view == View.NAMED
              ? Map.of("link", at(new JsonString("a")))
              : Map.<String, EditorResult.Value>of();
      elements.add(element("b", "reader", LOCAL, link));
    }
    if (!component().equals(LOCAL)) {
      groups.add(
          new EditorResult.Group(
              LOCAL,
              "style",
              Map.of("small", "INTEGER", "large", "INTEGER"),
              Set.of("small", "large"),
              Map.of(),
              Map.of()));
      blocks.add(
          new EditorResult.Setting(
              "style",
              LOCAL,
              AT,
              AT,
              Map.of("small", at(new JsonInteger(11)), "large", at(new JsonInteger(29)))));
    }
    var metadata = new EditorResult.Metadata(kinds, Map.of(), List.of(), groups);
    return new EditorResult.SolvedBinding(
        metadata,
        groups.stream().map(EditorResult.Group::component).toList(),
        CONSTRAINTS,
        elements,
        blocks,
        _ -> new byte[32]);
  }

  /// A named reader has a single link to the trace. A peer reader leaves the link out.
  private static EditorResult.Kind reader() {
    return new EditorResult.Kind(
        LOCAL,
        "reader",
        Map.of("link", "ELEMENT", "route", "DATA_FILE"),
        List.of(),
        List.of(),
        Optional.empty(),
        Set.of("link", "route"),
        Map.of(),
        Map.of(),
        Optional.of(Set.of("route")));
  }

  /// Both scalar and record declarations supply the same optional field through different paths.
  private EditorResult.Kind trace(boolean after) {
    var source = input(after, "binding", "after");
    var facts = new JsonObject(source == JsonNull.NULL ? Map.of() : Map.of("inherits", source));
    var choices = words(input(after, "choices", "afterChoices"));
    String member = records() ? "parts" : "width";
    var presentation =
        records()
            ? new EditorResult.MemberPresentation(new JsonObject(Map.of()), Map.of("width", facts))
            : new EditorResult.MemberPresentation(facts, Map.of());
    var fields =
        records()
            ? Map.of("parts", List.of(new EditorResult.Field("width", type(), true, choices)))
            : Map.<String, List<EditorResult.Field>>of();
    return new EditorResult.Kind(
        component(),
        "trace",
        Map.of(member, records() ? "RECORDS" : type(), "route", "DATA_FILE"),
        List.of(),
        List.of(),
        Optional.empty(),
        Set.of(member, "route"),
        records() || choices.isEmpty() ? Map.of() : Map.of("width", choices),
        fields,
        Optional.of(Set.of("route")),
        Map.of(),
        new EditorResult.Presentation(Map.of(member, presentation), List.of()));
  }

  /// The setting order is independent of the order of the element's choice words.
  private EditorResult.Group settings(boolean after) {
    var words =
        words(row.getOrDefault("settingChoices", row.getOrDefault("choices", JsonNull.NULL)));
    var defaults = new TreeMap<String, EditorResult.MemberPresentation>();
    if (input(after, "defaults", "afterDefaults") instanceof JsonObject(var items)) {
      items.forEach((name, value) ->
          defaults.put(
              name,
              new EditorResult.MemberPresentation(
                  new JsonObject(Map.of("default", value)), Map.of())));
    }
    return new EditorResult.Group(
        component(),
        group(),
        Map.of("small", type(), "large", type()),
        Set.of("small", "large"),
        words.isEmpty() ? Map.of() : Map.of("small", words, "large", words),
        Map.of(),
        new EditorResult.Presentation(defaults, List.of()));
  }

  private Map<String, EditorResult.Value> values(boolean after) {
    if (records()) return Map.of("parts", at(input(after, "records", "afterRecords")));
    return row.containsKey("written") ? Map.of("width", at(row.get("written"))) : Map.of();
  }

  private static Map<String, EditorResult.Value> values(JsonValue data) {
    var values = new TreeMap<String, EditorResult.Value>();
    if (data instanceof JsonObject(var items))
      items.forEach((name, value) -> values.put(name, at(value)));
    return values;
  }

  private static EditorResult.Value at(JsonValue value) {
    return new EditorResult.Value(value, AT, AT);
  }

  private static EditorResult.Element element(
      String name, String kind, String component, Map<String, EditorResult.Value> members) {
    return new EditorResult.Element(
        name, kind, component, AT, AT, AT, AT, Optional.empty(), Optional.empty(), members);
  }
}
