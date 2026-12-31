package org.assemblyengine.cli;

import java.math.BigInteger;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import org.assemblyengine.authoring.api.BoxGesture;
import org.assemblyengine.authoring.api.BoxInput;
import org.assemblyengine.authoring.api.Pick;
import org.assemblyengine.authoring.api.SequenceGesture;
import org.assemblyengine.authoring.api.SequenceInput;
import org.assemblyengine.authoring.api.SequencePreviewTool;
import org.assemblyengine.authoring.api.ToolDeclaration;
import org.assemblyengine.authoring.api.ToolGesture;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.command.NumericValue;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;

/// Validates gesture inputs and publishes selections only after the tool's state and edit pass.
final class ToolInputs {
  private final ToolDeclaration declaration;
  private final Map<String, EditorResult.Element> captured = new LinkedHashMap<>();
  private final Map<String, List<String>> selections = new LinkedHashMap<>();
  private final Map<String, Interval> intervals = new LinkedHashMap<>();
  private final Function<EditorResult.Element, Optional<Element>> reader;

  /// The accepted exact endpoints retain their language spellings for the response.
  record Interval(NumericValue from, NumericValue to) {}

  /// Validation either admits one immutable callback input or supplies an ordinary refusal.
  sealed interface Checked {
    /// An ordered selection ready for its callback, with its elements when the captured site can
    /// give every one of them.
    record Selection(
        String name, List<String> identities, List<Name> names, Optional<List<Element>> elements)
        implements Checked {}

    /// An exact interval ready for its callback.
    record Range(String name, Interval value) implements Checked {}

    /// A complete placement ready for its callback, with no separate selection to publish.
    record Placement(ToolRequest.Gesture request) implements Checked {}

    /// A refusal that calls no component code.
    record Refused(String message, Map<String, JsonValue> data) implements Checked {}
  }

  /// The inputs of a session over the captured elements. `reader` gives an element of the captured
  /// site as an authoring part reads it, or nothing when the site does not hold what one needs.
  ToolInputs(
      ToolDeclaration declaration,
      List<EditorResult.Element> elements,
      Function<EditorResult.Element, Optional<Element>> reader) {
    this.declaration = declaration;
    this.reader = reader;
    elements.forEach(element -> captured.put(element.name(), element));
  }

  /// Applies count, duplicate, existence and kind checks in separate precedence phases.
  Checked pick(ToolRequest.Pick request) {
    Optional<Pick> declared =
        declaration.picks().stream()
            .filter(pick -> pick.name().text().equals(request.pick()))
            .findFirst();
    if (declared.isEmpty()) {
      return refused("Unknown pick", "pick", request.pick());
    }
    Pick pick = declared.orElseThrow();
    if (request.elements().size() < pick.min() || request.elements().size() > pick.max()) {
      return refused("Pick count", "pick", request.pick());
    }

    var seen = new LinkedHashSet<String>();
    for (String name : request.elements()) {
      if (!seen.add(name)) {
        return refused("Duplicate element", "element", name);
      }
    }
    for (String name : request.elements()) {
      if (!captured.containsKey(name)) {
        return refused("Unknown element", "element", name);
      }
    }

    for (String name : request.elements()) {
      String kind = java.util.Objects.requireNonNull(captured.get(name)).kind();
      if (pick.kinds().stream().noneMatch(accepted -> accepted.text().equals(kind))) {
        return new Checked.Refused(
            "Wrong kind", Map.of("element", new JsonString(name), "kind", new JsonString(kind)));
      }
    }
    return new Checked.Selection(
        request.pick(),
        request.elements(),
        request.elements().stream().map(WorkerBinding::local).map(Name::new).toList(),
        handed(request.elements()));
  }

  /// The captured elements of a checked selection, in its order, or nothing when one of them cannot
  /// be handed over: a part gets all of a selection or only its names.
  private Optional<List<Element>> handed(List<String> names) {
    List<Element> elements =
        names.stream().map(captured::get).map(reader).flatMap(Optional::stream).toList();
    return elements.size() == names.size() ? Optional.of(elements) : Optional.empty();
  }

  /// Resolves the declared name before validating either endpoint and comparing exactly.
  Checked range(ToolRequest.Range request) {
    if (declaration.ranges().stream()
        .noneMatch(range -> range.name().text().equals(request.range()))) {
      return refused("Unknown range", "range", request.range());
    }
    Optional<NumericValue> from = Engine.number(request.from());
    if (from.isEmpty()) {
      return invalidNumber(request.range(), "from");
    }
    Optional<NumericValue> to = Engine.number(request.to());
    if (to.isEmpty()) {
      return invalidNumber(request.range(), "to");
    }

    NumericValue lower = from.orElseThrow();
    NumericValue upper = to.orElseThrow();
    BigInteger left =
        BigInteger.valueOf(lower.numerator()).multiply(BigInteger.valueOf(upper.denominator()));
    BigInteger right =
        BigInteger.valueOf(upper.numerator()).multiply(BigInteger.valueOf(lower.denominator()));
    if (left.compareTo(right) > 0) {
      return refused("Reversed range", "range", request.range());
    }
    return new Checked.Range(request.range(), new Interval(lower, upper));
  }

  /// Matches the captured declaration before checking the inclusive point count.
  Checked gesture(ToolRequest.Gesture request) {
    Optional<ToolGesture> offered = declaration.gesture();
    if (offered.isEmpty()) {
      return refused("Unknown gesture", "gesture", request.type());
    }
    ToolGesture declared = offered.orElseThrow();
    if (declared instanceof BoxGesture && request.input() instanceof BoxInput) {
      return new Checked.Placement(request);
    }
    if (!(declared instanceof SequenceGesture limits)
        || !(request.input() instanceof SequenceInput sequence)) {
      return refused("Unknown gesture", "gesture", request.type());
    }

    if ((request.preview() || !request.explicitHeights().isEmpty())
        && !(declaration.tool() instanceof SequencePreviewTool)) {
      return refused("Unknown gesture", "gesture", request.type());
    }
    int count = sequence.points().size();
    int minimum = request.preview() ? 1 : limits.min();
    return count < minimum || count > limits.max()
        ? refused("Gesture count", "gesture", request.type())
        : new Checked.Placement(request);
  }

  /// Publishes only an accepted input after its state and proposal have been validated.
  void accept(Checked input) {
    switch (input) {
      case Checked.Selection selection -> selections.put(selection.name(), selection.identities());
      case Checked.Range range -> intervals.put(range.name(), range.value());
      case Checked.Placement _, Checked.Refused _ ->
          throw new IllegalArgumentException("input has no selection or range to publish");
    }
  }

  /// Projects selections in declaration order, initially empty even for a positive minimum.
  JsonArray picks() {
    return new JsonArray(
        declaration.picks().stream()
            .<JsonValue>map(pick -> {
              var fields = new LinkedHashMap<>(pick(pick).members());
              List<String> selected = selections.getOrDefault(pick.name().text(), List.of());
              fields.put(
                  "elements",
                  new JsonArray(selected.stream().<JsonValue>map(JsonString::new).toList()));
              return new JsonObject(fields);
            })
            .toList());
  }

  /// Projects accepted range spellings, with null for inputs not yet supplied.
  JsonArray ranges() {
    return new JsonArray(
        declaration.ranges().stream()
            .<JsonValue>map(range -> {
              Interval value = intervals.get(range.name().text());
              JsonValue interval =
                  value == null
                      ? JsonNull.NULL
                      : new JsonObject(
                          Map.of(
                              "from",
                              new JsonString(value.from().text()),
                              "to",
                              new JsonString(value.to().text())));
              return new JsonObject(
                  Map.of("name", new JsonString(range.name().text()), "value", interval));
            })
            .toList());
  }

  /// Projects pick declarations without session values.
  static JsonArray declaredPicks(ToolDeclaration declaration) {
    return new JsonArray(declaration.picks().stream().<JsonValue>map(ToolInputs::pick).toList());
  }

  /// Projects numeric input declarations without session values.
  static JsonArray declaredRanges(ToolDeclaration declaration) {
    return new JsonArray(
        declaration.ranges().stream()
            .<JsonValue>map(
                range -> new JsonObject(Map.of("name", new JsonString(range.name().text()))))
            .toList());
  }

  /// Converts the engine's exact value to the extension API without rounding.
  static Rational rational(NumericValue value) {
    return new Rational(value.numerator(), value.denominator());
  }

  private static Checked.Refused refused(String message, String field, String name) {
    return new Checked.Refused(message, Map.of(field, new JsonString(name)));
  }

  private static Checked.Refused invalidNumber(String name, String endpoint) {
    return new Checked.Refused(
        "Invalid number",
        Map.of("range", new JsonString(name), "endpoint", new JsonString(endpoint)));
  }

  /// Kinds sort independently of declaration order and selected element order.
  private static JsonObject pick(Pick pick) {
    JsonArray kinds =
        new JsonArray(
            pick.kinds().stream()
                .map(Name::text)
                .sorted(CodePointOrder.INSTANCE)
                .<JsonValue>map(JsonString::new)
                .toList());
    return new JsonObject(
        Map.of(
            "name",
            new JsonString(pick.name().text()),
            "kinds",
            kinds,
            "min",
            new JsonInteger(pick.min()),
            "max",
            new JsonInteger(pick.max())));
  }
}
