package org.assemblyengine.cli;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.assemblyengine.authoring.api.DesignEdit;
import org.assemblyengine.authoring.api.DesignKey;
import org.assemblyengine.authoring.api.DesignLink;
import org.assemblyengine.authoring.api.DesignRow;
import org.assemblyengine.authoring.api.DesignValue;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.editor.DesignChange;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.solve.DesignLinks;
import org.assemblyengine.engine.solve.LockedComponent;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;

/// One solve's design questions. A view is a capability held only by this solve. Checking identity
/// also prevents a solver from supplying a fabricated element with a real peer's name.
final class WorkerLinks {
  private final EditorResult.SolvedBinding binding;
  private final String solver;
  private final String target;
  private final Map<String, EditorResult.Source> sources;
  private final List<LockedComponent> parts;
  private final Map<String, Subject> subjects = new LinkedHashMap<>();
  private @Nullable DesignLinks questions;
  private EditorResult.@Nullable SolvedBinding captured;
  private DesignLinks.@Nullable Proposal proposal;
  private DesignLinks.@Nullable Checked checked;

  /// Retain the original target view and the inputs to any later design questions.
  WorkerLinks(
      EditorResult.SolvedBinding binding,
      String solver,
      EditorResult.Element target,
      Element view,
      Map<String, EditorResult.Source> sources,
      List<LockedComponent> parts) {
    this.binding = binding;
    this.solver = solver;
    this.target = target.name();
    this.sources = sources;
    this.parts = parts;
    subjects.put(target.name(), new Subject(target, view));
  }

  /// The captured element and the actual worker view given to this solver.
  private record Subject(EditorResult.Element element, Element view) {}

  /// Repeated peer queries return the same view, so identity checks need one entry per peer.
  Element peer(EditorResult.Element peer, Element view) {
    return subjects.computeIfAbsent(peer.name(), _ -> new Subject(peer, view)).view();
  }

  /// Build the namespace only when a solver actually uses a design question.
  private DesignLinks questions() {
    if (questions == null) {
      captured =
          new EditorResult.SolvedBinding(
              binding.metadata(),
              binding.uses(),
              binding.constraints(),
              binding.elements(),
              binding.settings(),
              binding.ownDigests(),
              DesignLinks.requirements(parts),
              Engine.blockNames(sources));
      questions = new DesignLinks(captured, solver, target);
    }
    return questions;
  }

  /// Only the actual view can name the subject. Another element with the same name is refused.
  private EditorResult.Element subject(DesignLink link) {
    var subject = subjects.get(link.subject().name().text());
    // The worker's final element view uses object identity. Never call equals on a supplied view.
    if (subject == null || !subject.view().equals(link.subject())) {
      throw new IllegalArgumentException(
          target + " needs its own element or a peer returned to this solve");
    }
    return subject.element();
  }

  /// Convert only the declared projection to values the authoring API exposes.
  List<DesignRow> incoming(DesignLink link) {
    var rows =
        questions()
            .incoming(
                subject(link),
                link.component(),
                link.kind().text(),
                link.reference().text(),
                words(link.members()));
    var kind =
        binding.metadata().kinds().stream()
            .filter(
                k -> k.component().equals(link.component()) && k.name().equals(link.kind().text()))
            .findFirst()
            .orElseThrow();
    return rows.stream().map(row -> row(link, kind, row)).toList();
  }

  /// Tie each predicted addition to the exact projection the solver read.
  void predict(DesignLink link, List<Name> additions) {
    questions()
        .predict(
            subject(link),
            link.component(),
            link.kind().text(),
            link.reference().text(),
            words(link.members()),
            words(additions));
  }

  /// The unkeyed condition includes every matching element.
  void requireUnlinked(DesignLink link, List<Name> additions) {
    requireEmptyProjection(link);
    questions()
        .requireUnlinked(
            subject(link),
            link.component(),
            link.kind().text(),
            link.reference().text(),
            words(additions));
  }

  /// A keyed condition compares only a written integer or local name.
  void requireUnlinked(DesignLink link, DesignKey key, Name addition) {
    requireEmptyProjection(link);
    JsonValue value =
        switch (key.value()) {
          case DesignValue.IntegerValue integer -> new JsonInteger(integer.value());
          case DesignValue.Word word -> new JsonString(word.value().text());
          case DesignValue.NumberValue _,
              DesignValue.Words _,
              DesignValue.Integers _,
              DesignValue.Positions _,
              DesignValue.BoxValue _,
              DesignValue.ResourceId _,
              DesignValue.Records _ ->
              throw new IllegalArgumentException("invalid creation key " + key.member().text());
        };
    questions()
        .requireUnlinked(
            subject(link),
            link.component(),
            link.kind().text(),
            link.reference().text(),
            new DesignLinks.Key(key.member().text(), value),
            addition.text());
  }

  private static void requireEmptyProjection(DesignLink link) {
    if (!link.members().isEmpty())
      throw new IllegalArgumentException("a creation condition takes no projection");
  }

  Name firstUnused(List<Name> candidates) {
    return new Name(questions().firstUnused(words(candidates)));
  }

  private static List<String> words(List<Name> names) {
    return List.copyOf(names).stream().map(Name::text).toList();
  }

  /// For a solution without edits the original binding is also the proposed one. Otherwise the
  /// design printer will supply the two bindings after checking the ordinary observations.
  void prepare(List<DesignEdit> edits) {
    if (questions == null) return;
    var additions =
        edits.stream()
            .filter(DesignEdit.NewElement.class::isInstance)
            .map(DesignEdit.NewElement.class::cast)
            .map(DesignOffer::added)
            .map(DesignChange.NewElement.class::cast)
            .toList();
    proposal = questions.proposal(additions).orElse(null);
    if (proposal != null && edits.isEmpty()) {
      var before = Objects.requireNonNull(captured);
      checked = proposal.check(before, before);
    }
  }

  Optional<DesignLinks.Proposal> proposal() {
    return Optional.ofNullable(proposal);
  }

  void checked(DesignLinks.Checked result) {
    checked = result;
  }

  Optional<JsonObject> evidence() {
    if (proposal != null && checked == null)
      throw new IllegalStateException("unchecked design conditions");
    return Optional.ofNullable(checked).map(DesignLinks.Checked::evidence);
  }

  Optional<JsonArray> observation() {
    return Optional.ofNullable(checked).flatMap(DesignLinks.Checked::observation);
  }

  /// Only written values reach the solver. A reference's source and effective names are separate so
  /// an explicit default stays distinguishable from an omitted member.
  private static DesignRow row(DesignLink link, EditorResult.Kind kind, DesignLinks.Row row) {
    var values = new LinkedHashMap<Name, DesignValue>();
    row.written()
        .forEach((member, value) ->
            values.put(
                new Name(member),
                value(
                    Objects.requireNonNull(kind.members().get(member)),
                    kind.fields().getOrDefault(member, List.of()),
                    value)));
    var reference = row.effective();
    var names = reference instanceof JsonArray list ? list.elements() : List.of(reference);
    return new DesignRow(
        link.component(),
        link.kind(),
        new Name(row.name()),
        link.reference(),
        names.stream().map(WorkerLinks::word).toList(),
        row.defaulted(),
        values);
  }

  /// Read each bound value by its declaration, retaining the order of lists and records.
  private static DesignValue value(String type, List<EditorResult.Field> fields, JsonValue value) {
    return switch (type) {
      case "INTEGER" -> new DesignValue.IntegerValue(integer(value));
      case "NUMBER" -> {
        var number = Engine.number(text(value)).orElseThrow();
        yield new DesignValue.NumberValue(new Rational(number.numerator(), number.denominator()));
      }
      case "NAME", "ELEMENT", "CHOICE", "SLOT" -> new DesignValue.Word(word(value));
      case "ELEMENTS" ->
          new DesignValue.Words(items(value).stream().map(WorkerLinks::word).toList());
      case "INTEGERS" ->
          new DesignValue.Integers(items(value).stream().map(WorkerLinks::integer).toList());
      case "POSITIONS" ->
          new DesignValue.Positions(items(value).stream().map(WorkerLinks::position).toList());
      case "BOX" -> {
        var corners = ((JsonObject) value).members();
        yield new DesignValue.BoxValue(
            new Box(
                position(Objects.requireNonNull(corners.get("min"))),
                position(Objects.requireNonNull(corners.get("max")))));
      }
      case "RESOURCE_ID" -> new DesignValue.ResourceId(text(value));
      case "RECORDS" ->
          new DesignValue.Records(
              items(value).stream().map(item -> fields(fields, (JsonObject) item)).toList());
      default -> throw new IllegalArgumentException("unreadable design member type " + type);
    };
  }

  /// Record field omission matters independently of the field's declaration.
  private static Map<Name, DesignValue> fields(
      List<EditorResult.Field> declared, JsonObject record) {
    var values = new LinkedHashMap<Name, DesignValue>();
    for (var field : declared) {
      var written = record.members().get(field.name());
      if (written != null)
        values.put(new Name(field.name()), value(field.type(), List.of(), written));
    }
    return values;
  }

  private static Position position(JsonValue value) {
    var axes = items(value);
    return new Position(integer(axes.get(0)), integer(axes.get(1)), integer(axes.get(2)));
  }

  private static List<JsonValue> items(JsonValue value) {
    return ((JsonArray) value).elements();
  }

  private static long integer(JsonValue value) {
    return ((JsonInteger) value).value();
  }

  private static String text(JsonValue value) {
    return ((JsonString) value).value();
  }

  private static Name word(JsonValue value) {
    return new Name(text(value));
  }
}
