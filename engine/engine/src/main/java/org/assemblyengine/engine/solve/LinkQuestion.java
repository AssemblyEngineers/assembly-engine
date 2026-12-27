package org.assemblyengine.engine.solve;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.schema.Forms;
import org.jspecify.annotations.Nullable;

/// The peer origin is part of the identity of the view the solver used.
record LinkQuestion(
    Direction direction,
    Subject subject,
    String component,
    String kind,
    String reference,
    List<String> members)
    implements Comparable<LinkQuestion> {
  /// Direction also sets canonical order.
  enum Direction {
    INCOMING,
    OUTGOING
  }

  private static final Comparator<LinkQuestion> ORDER =
      Comparator.comparing(LinkQuestion::direction)
          .thenComparing(q -> q.subject().name(), CodePointOrder.INSTANCE)
          .thenComparing(LinkQuestion::component, CodePointOrder.INSTANCE)
          .thenComparing(LinkQuestion::kind, CodePointOrder.INSTANCE)
          .thenComparing(LinkQuestion::reference, CodePointOrder.INSTANCE)
          .thenComparing(LinkQuestion::members, LinkQuestion::compareMembers)
          .thenComparing(
              q -> q.subject().parent(), Comparator.nullsFirst(Comparator.naturalOrder()));

  LinkQuestion {
    members = List.copyOf(members);
  }

  @Override
  public int compareTo(LinkQuestion other) {
    return ORDER.compare(this, other);
  }

  /// A shorter prefix sorts before a longer projection with the same first members.
  private static int compareMembers(List<String> first, List<String> second) {
    int common = Math.min(first.size(), second.size());
    for (int i = 0; i < common; i++) {
      int compared = CodePointOrder.INSTANCE.compare(first.get(i), second.get(i));
      if (compared != 0) return compared;
    }
    return Integer.compare(first.size(), second.size());
  }

  /// A directly supplied target has no parent. A neighborhood can return it as a peer.
  record Subject(String name, String component, String kind, @Nullable PeerOrigin parent) {
    JsonArray wire() {
      return SolveInputs.encodeKinds(List.of(name, component, kind));
    }

    JsonValue origin() {
      return parent == null ? JsonNull.NULL : parent.wire(component);
    }

    /// A peer origin must agree with the subject and the solver that asked for it.
    static Subject read(JsonValue value, JsonValue origin, String solver) {
      var parts = LinkDeclaration.exact(value, 3);
      String component = componentId(parts.get(1));
      String kind = LinkDeclaration.word(parts.get(2));
      if (origin != JsonNull.NULL && !component.equals(solver)) throw SolveInputs.invalid();
      return new Subject(
          LinkDeclaration.word(parts.getFirst()),
          component,
          kind,
          origin == JsonNull.NULL ? null : PeerOrigin.read(origin, component, kind));
    }

    /// A renamed target or a peer that is no longer in the parent's scope cannot answer.
    EditorResult.Element check(EditorResult.SolvedBinding binding, String solver, String target) {
      var origin = parent;
      boolean direct = origin == null && name.equals(target);
      boolean returned =
          origin != null
              && component.equals(solver)
              && (!name.equals(target) || origin.query().equals("peerNeighborhoods"));
      if (!direct && !returned) {
        throw new IllegalArgumentException("invalid design question subject " + name);
      }
      return binding.elements().stream()
          .filter(element ->
              name.equals(element.name())
                  && component.equals(element.component())
                  && kind.equals(element.kind()))
          .findFirst()
          .orElseThrow(() -> new IllegalArgumentException("the subject " + name + " changed"));
    }

    void checkParent(PeerOrigin.Replay parents) {
      if (parent != null && !parents.returns(parent, name)) {
        throw new IllegalArgumentException("the peer query no longer returns " + name);
      }
    }
  }

  private static String componentId(JsonValue value) {
    String id = LinkDeclaration.text(value);
    if (!Forms.COMPONENT_ID.matcher(id).matches()) throw SolveInputs.invalid();
    return id;
  }

  /// The same projection serves the worker, the edited design and the next compile.
  Answer answer(EditorResult.SolvedBinding binding, String solver, String target) {
    var owner = subject.check(binding, solver, target);
    var declared = declaration(binding, solver);
    if (direction == Direction.OUTGOING) return Outgoing.answer(this, binding, owner, declared);
    var fields = declarations(declared);
    var rows =
        binding.elements().stream()
            .filter(element ->
                element.component().equals(component)
                    && element.kind().equals(kind)
                    && !element.name().equals(subject.name()))
            .filter(element ->
                declared
                    .named(element, reference)
                    .filter(value -> NamedByQueries.holds(value, subject.name()))
                    .isPresent())
            .sorted(Comparator.comparing(EditorResult.Element::name, CodePointOrder.INSTANCE))
            .map(element -> row(declared, element))
            .toList();
    return new Answer(this, fields, rows, JsonNull.NULL);
  }

  /// A lost declaration or component requirement leaves a readable question without an answer.
  Optional<Answer> replay(EditorResult.SolvedBinding binding, String solver, String target) {
    try {
      return Optional.of(answer(binding, solver, target));
    } catch (IllegalArgumentException changed) {
      return Optional.empty();
    }
  }

  /// Both the solver and the selected component must be in use, with a path between them.
  EditorResult.Kind declaration(EditorResult.SolvedBinding binding, String solver) {
    var reach = binding.requires().get(solver);
    if (reach == null
        || !binding.uses().contains(solver)
        || !binding.uses().contains(component)
        || (!component.equals(solver) && !reach.contains(component))
        || component.equals("kernel")) {
      throw new IllegalArgumentException(solver + " cannot ask about " + component + " " + kind);
    }
    return binding.metadata().kinds().stream()
        .filter(
            candidate -> candidate.component().equals(component) && candidate.name().equals(kind))
        .findFirst()
        .orElseThrow(() -> new IllegalArgumentException(component + " declares no kind " + kind));
  }

  /// Include the reference once even when the solver also requests its written value.
  private Set<String> names() {
    var names = new TreeSet<String>(CodePointOrder.INSTANCE);
    names.addAll(members);
    names.add(reference);
    return names;
  }

  private List<LinkDeclaration> declarations(EditorResult.Kind declared) {
    return names().stream().map(name -> LinkDeclaration.member(declared, name, reference)).toList();
  }

  /// Preserve omission independently of the name the reference supplies by default.
  Map<String, JsonValue> written(EditorResult.Element element) {
    var written = new LinkedHashMap<String, JsonValue>();
    for (String name : members) {
      var value = element.members().get(name);
      if (value != null) written.put(name, value.value());
    }
    return written;
  }

  /// A matching element supplies both the reference and the projection.
  private DesignLinks.Row row(EditorResult.Kind declared, EditorResult.Element element) {
    return new DesignLinks.Row(
        element.name(),
        !element.members().containsKey(reference),
        declared.named(element, reference).orElseThrow(),
        written(element));
  }

  /// The requested declarations matter even when the answer is empty.
  record Answer(
      LinkQuestion question,
      List<LinkDeclaration> declarations,
      List<DesignLinks.Row> rows,
      JsonValue source) {
    Answer {
      declarations = List.copyOf(declarations);
      rows = List.copyOf(rows);
    }

    /// A question carries its own scope and declarations, independent of the current site.
    JsonArray wire() {
      return new JsonArray(
          List.of(
              new JsonString(question.direction() == Direction.INCOMING ? "incoming" : "outgoing"),
              question.subject().wire(),
              question.subject().origin(),
              new JsonString(question.component()),
              new JsonString(question.kind()),
              new JsonString(question.reference()),
              SolveInputs.encodeKinds(question.members()),
              new JsonArray(declarations.stream().<JsonValue>map(LinkDeclaration::wire).toList()),
              question.direction() == Direction.INCOMING
                  ? new JsonArray(rows.stream().<JsonValue>map(this::wireRow).toList())
                  : new JsonArray(
                      List.of(
                          source,
                          new JsonArray(rows.stream().<JsonValue>map(this::values).toList())))));
    }

    /// Write one slot for every requested member, including omitted ones.
    private JsonArray wireRow(DesignLinks.Row row) {
      return new JsonArray(
          List.of(
              new JsonString(row.name()),
              new JsonString(row.defaulted() ? "default" : "written"),
              row.effective(),
              values(row)));
    }

    /// Both directions use the same member order and omission marker.
    private JsonArray values(DesignLinks.Row row) {
      return new JsonArray(
          question.members().stream()
              .map(name -> row.written().getOrDefault(name, JsonNull.NULL))
              .toList());
    }

    /// Compare declarations and earlier rows before admitting precisely the predicted additions.
    boolean extendsBy(Answer before, List<String> additions) {
      if (question.direction() == Direction.OUTGOING) return additions.isEmpty() && equals(before);
      if (!question.equals(before.question()) || !declarations.equals(before.declarations()))
        return false;
      var added = new TreeSet<String>(CodePointOrder.INSTANCE);
      added.addAll(additions);
      var unchanged = new ArrayList<DesignLinks.Row>();
      for (var row : rows) {
        if (!added.remove(row.name())) unchanged.add(row);
      }
      return added.isEmpty() && unchanged.equals(before.rows());
    }

    /// A key has a local meaning only within this question.
    void validateKey(DesignLinks.Key key) {
      var declaration =
          declarations.stream()
              .filter(member -> member.name().equals(key.member()))
              .findFirst()
              .orElseThrow(SolveInputs::invalid);
      if (!Set.of("INTEGER", "NAME").contains(declaration.type())) {
        throw new IllegalArgumentException(
            key.member() + " is neither an integer nor a local name");
      }
      if (declaration.type().equals("INTEGER") != (key.value() instanceof JsonInteger)) {
        throw new IllegalArgumentException(
            "the key for " + key.member() + " must be of type " + declaration.type());
      }
      declaration.validate(key.value());
    }

    /// A keyed absence applies only to a written value. No fallback can claim an omitted key.
    List<String> matching(DesignLinks.Key key) {
      return rows.stream()
          .filter(row -> key.value().equals(row.written().get(key.member())))
          .map(DesignLinks.Row::name)
          .toList();
    }

    List<String> names() {
      return rows.stream().map(DesignLinks.Row::name).toList();
    }
  }

  /// Read one incoming question without consulting a potentially changed component.
  static Answer read(JsonValue value, String solver) {
    var parts = LinkDeclaration.exact(value, 9);
    var direction =
        switch (LinkDeclaration.text(parts.getFirst())) {
          case "incoming" -> Direction.INCOMING;
          case "outgoing" -> Direction.OUTGOING;
          default -> throw SolveInputs.invalid();
        };
    var members = LinkDeclaration.words(parts.get(6));
    if (!members.equals(members.stream().distinct().sorted(CodePointOrder.INSTANCE).toList()))
      throw SolveInputs.invalid();
    var question =
        new LinkQuestion(
            direction,
            Subject.read(parts.get(1), parts.get(2), solver),
            componentId(parts.get(3)),
            LinkDeclaration.word(parts.get(4)),
            LinkDeclaration.word(parts.get(5)),
            members);
    if (direction == Direction.OUTGOING) return Outgoing.read(question, parts.get(7), parts.get(8));
    var declarations = question.readDeclarations(parts.get(7));
    return new Answer(
        question,
        List.copyOf(declarations.values()),
        question.readRows(parts.get(8), declarations),
        JsonNull.NULL);
  }

  /// No undeclared or repeated member may appear even in an empty answer.
  private Map<String, LinkDeclaration> readDeclarations(JsonValue value) {
    var fields = new LinkedHashMap<String, LinkDeclaration>();
    for (var entry : LinkDeclaration.array(value)) {
      var declaration = LinkDeclaration.read(entry, LinkDeclaration.Location.MEMBER);
      if (fields.put(declaration.name(), declaration) != null) throw SolveInputs.invalid();
      if (!declaration.name().equals(reference) && declaration.fallback() != JsonNull.NULL)
        throw SolveInputs.invalid();
    }
    if (!List.copyOf(fields.keySet()).equals(List.copyOf(names()))) throw SolveInputs.invalid();
    String type = Objects.requireNonNull(fields.get(reference)).type();
    if (!type.equals("ELEMENT") && !type.equals("ELEMENTS")) throw SolveInputs.invalid();
    return fields;
  }

  /// A row names the subject once regardless of repeated names in a list.
  private List<DesignLinks.Row> readRows(JsonValue value, Map<String, LinkDeclaration> fields) {
    var rows = new ArrayList<DesignLinks.Row>();
    String previous = "";
    for (var entry : LinkDeclaration.array(value)) {
      var parts = LinkDeclaration.exact(entry, 4);
      String name = PeerQueries.after(previous, parts.getFirst());
      if (name.equals(subject.name())) throw SolveInputs.invalid();
      previous = name;
      var effective = parts.get(2);
      var written = readWritten(parts.get(3), fields);
      boolean defaulted =
          referenceSource(parts.get(1), effective, Objects.requireNonNull(fields.get(reference)));
      if (members.contains(reference)
          && (defaulted
              ? written.containsKey(reference)
              : !effective.equals(written.get(reference)))) throw SolveInputs.invalid();
      rows.add(new DesignLinks.Row(name, defaulted, effective, written));
    }
    return List.copyOf(rows);
  }

  /// The order of the values is exactly the projection's order.
  Map<String, JsonValue> readWritten(JsonValue value, Map<String, LinkDeclaration> fields) {
    var values = LinkDeclaration.exact(value, members.size());
    var written = new LinkedHashMap<String, JsonValue>();
    for (int i = 0; i < members.size(); i++) {
      String member = members.get(i);
      var item = values.get(i);
      Objects.requireNonNull(fields.get(member)).validate(item);
      if (item != JsonNull.NULL) written.put(member, item);
    }
    return written;
  }

  /// A default is possible only when the declaration supplies that very name.
  private boolean referenceSource(JsonValue source, JsonValue effective, LinkDeclaration field) {
    field.validate(effective);
    if (!NamedByQueries.holds(effective, subject.name())) throw SolveInputs.invalid();
    return switch (LinkDeclaration.text(source)) {
      case "written" -> false;
      case "default" -> {
        if (!effective.equals(field.fallback())) throw SolveInputs.invalid();
        yield true;
      }
      default -> throw SolveInputs.invalid();
    };
  }
}
