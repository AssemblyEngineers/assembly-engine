package org.assemblyengine.engine.language;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiConsumer;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Origin;
import org.assemblyengine.engine.language.BuiltIn.Field;
import org.assemblyengine.engine.language.BuiltIn.Kind;
import org.assemblyengine.engine.language.SizedBox.Extent;
import org.assemblyengine.engine.language.TemplateGraph.Written;
import org.assemblyengine.engine.language.TemplateRows.Instance;
import org.assemblyengine.engine.language.syntax.SourceText;
import org.assemblyengine.engine.language.syntax.Syntax.Block;
import org.assemblyengine.engine.language.syntax.Syntax.IntegerValue;
import org.assemblyengine.engine.language.syntax.Syntax.ListValue;
import org.assemblyengine.engine.language.syntax.Syntax.Member;
import org.assemblyengine.engine.language.syntax.Syntax.Name;
import org.assemblyengine.engine.language.syntax.Syntax.NumberValue;
import org.assemblyengine.engine.language.syntax.Syntax.Parameter;
import org.assemblyengine.engine.language.syntax.Syntax.Parameters;
import org.assemblyengine.engine.language.syntax.Syntax.Placeholder;
import org.assemblyengine.engine.language.syntax.Syntax.RecordValue;
import org.assemblyengine.engine.language.syntax.Syntax.StringValue;
import org.assemblyengine.engine.language.syntax.Syntax.Value;
import org.assemblyengine.engine.language.syntax.Syntax.WordValue;
import org.jspecify.annotations.Nullable;

/// Each definition retains the requirements of its written uses and of the calls it forwards to.
final class TemplateInputs {
  /// The literal families accepted by a use, before checking field-specific choices.
  enum Type {
    INTEGER("a whole number"),
    NUMBER("a number"),
    WORD("a word"),
    STRING("a string"),
    POSITION("a position"),
    PROPERTY("a word or a whole number"),
    INVALID("a literal input");

    final String description;

    Type(String description) {
      this.description = description;
    }

    /// Lists and records can contain placeholders but cannot be supplied wholesale.
    static Type of(Field field) {
      return switch (field.kind()) {
        case INTEGER, LANGUAGE_VERSION, WORLD_FORMAT -> INTEGER;
        case NUMBER -> NUMBER;
        case ELEMENT, NAME, SLOT, ADOPTION, LOOK, CHOICE -> WORD;
        case RESOURCE_ID, DATA_FILE, KIT_DATA_FILE, STRING -> STRING;
        case POINT -> POSITION;
        case COMPONENT_IDS,
            SOLVED_DATA_FILE,
            POSITIONS,
            RECORDS,
            ELEMENTS,
            INTEGERS,
            PROPERTIES,
            USES,
            ROLES,
            BOX ->
            INVALID;
      };
    }

    /// Describe the supplied spelling in a mismatch finding.
    static String describe(Value value) {
      if (value instanceof IntegerValue) return INTEGER.description;
      if (value instanceof NumberValue) return NUMBER.description;
      if (value instanceof StringValue) return STRING.description;
      if (value instanceof WordValue) return WORD.description;
      return value instanceof ListValue ? "a list" : "a record";
    }

    boolean admits(Type other) {
      return this == other
          || (this == NUMBER && other == INTEGER)
          || (this == PROPERTY && (other == INTEGER || other == WORD));
    }
  }

  /// One written constraint and its source, including constraints reached through calls.
  record Use(Field field, Type type, Origin origin, Extent extent, Placeholder placeholder) {
    /// Describe the field's choices or the particular form its value must take.
    String requirement() {
      if (field.socket().isPresent()) return field.socket().orElseThrow().alternatives();
      if (!field.choices().isEmpty()) return "one of " + String.join(", ", field.choices());
      if (field.kind() == Kind.RESOURCE_ID) {
        return "a quoted resource ID with a lowercase namespace, a colon and a lowercase path";
      }
      if (field.kind() == Kind.DATA_FILE) return "a quoted path to an existing data file";
      if (field.kind() == Kind.KIT_DATA_FILE) return "a quoted path to an existing kit";
      return type.description;
    }
  }

  /// A declaration accumulates the intersection of all accepted values.
  static final class Input {
    final Parameter declaration;
    final List<Use> uses = new ArrayList<>();
    private Type type = Type.INVALID;
    private List<String> choices = List.of();
    private boolean used;

    Input(Parameter declaration) {
      this.declaration = declaration;
    }

    /// Narrow the accepted family and choices, retaining the earlier use on conflict.
    boolean require(Use use) {
      used = true;
      Type next = use.type();
      if (next == Type.INVALID
          || (type != Type.INVALID && !type.admits(next) && !next.admits(type))) {
        return false;
      }
      if (type == Type.INVALID || type.admits(next)) type = next;
      if (!use.field().choices().isEmpty()) {
        var allowed = use.field().choices();
        if (!choices.isEmpty()) allowed = choices.stream().filter(allowed::contains).toList();
        if (allowed.isEmpty()) return false;
        choices = allowed;
      }
      uses.add(use);
      return true;
    }

    /// Describe the combined constraint, keeping any more specific string requirement.
    String requirement() {
      for (var use : uses) {
        if (use.field().socket().isPresent()) return use.requirement();
      }
      if (!choices.isEmpty()) return "one of " + String.join(", ", choices);
      if (type == Type.STRING) {
        for (var use : uses) {
          if (use.field().kind() != Kind.STRING) return use.requirement();
        }
      }
      return type.description;
    }

    /// Link the earlier constraints that rule out the new choices, in written order.
    Origin[] conflictingUses(Use next) {
      if (type != next.type()) {
        for (var earlier : uses) {
          if (earlier.type() == type) return new Origin[] {earlier.origin()};
        }
        throw new IllegalStateException("No use of the inferred type");
      }
      var remaining = new ArrayList<>(next.field().choices());
      var conflicts = new ArrayList<Origin>();
      for (var earlier : uses) {
        var allowed = earlier.field().choices();
        if (allowed.isEmpty()) continue;
        if (next.field().choices().stream().noneMatch(allowed::contains)) {
          return new Origin[] {earlier.origin()};
        }
        if (remaining.retainAll(allowed)) conflicts.add(earlier.origin());
        if (remaining.isEmpty()) break;
      }
      return conflicts.toArray(Origin[]::new);
    }
  }

  private final TemplateGraph graph;
  private final TemplateSources sources;
  private final Binder binder;
  private final Written owner;
  private final BiConsumer<Use, WordValue> local;
  private final Map<String, Input> inputs = new LinkedHashMap<>();
  private final BoxConstraints boxes = new BoxConstraints();
  private final Map<String, Value> defaults = new LinkedHashMap<>();

  /// Keep the first declaration so a duplicate has one related site.
  TemplateInputs(
      TemplateGraph graph, Binder binder, Written owner, BiConsumer<Use, WordValue> local) {
    this.graph = graph;
    this.sources = graph.sources;
    this.binder = binder;
    this.owner = owner;
    this.local = local;
    for (var parameter :
        owner
            .block()
            .declaration()
            .flatMap(d -> d.parameters())
            .map(Parameters::items)
            .orElse(List.of())) {
      String name = parameter.name().text();
      var first = inputs.putIfAbsent(name, new Input(parameter));
      if (first != null) {
        sources.finding(
            Code.TEMPLATE_INPUT,
            Cause.DUPLICATE_INPUT,
            "`" + owner.name() + "` declares `" + name + "` twice.",
            declaration(parameter),
            declaration(first.declaration));
      }
    }
  }

  private Origin declaration(Parameter parameter) {
    return sources.mark(owner.source(), parameter.name(), "Input");
  }

  private Origin value(SourceText source, Value value, String label) {
    return new Origin(label, sources.range(source, value.offset()));
  }

  void require(Placeholder placeholder, Field field, Type type) {
    require(placeholder, field, type, Extent.NONE);
  }

  /// Preserve the axis of a scalar size when an input passes through another template.
  void require(Placeholder placeholder, Field field, Type type, Extent extent) {
    require(
        placeholder,
        new Use(field, type, value(owner.source(), placeholder, "Use"), extent, placeholder));
  }

  /// Report incompatible uses at the later placeholder.
  private void require(Placeholder placeholder, Use use) {
    String name = placeholder.text();
    var input = inputs.get(name);
    var mark = value(owner.source(), placeholder, "Use");
    if (input == null) {
      sources.finding(
          Code.TEMPLATE_INPUT,
          Cause.UNKNOWN_INPUT,
          "`" + owner.name() + "` has no input named `" + name + "`.",
          "Declare `" + name + "` or use a declared input.",
          mark);
    } else if (!input.require(use)) {
      if (use.type() == Type.INVALID) {
        sources.finding(
            Code.TEMPLATE_TYPE,
            Cause.CONFLICT,
            "`" + name + "` cannot supply a whole record or list.",
            "Write the record or list and use the input for an individual value.",
            mark);
      } else {
        sources.finding(
            Code.TEMPLATE_TYPE,
            Cause.CONFLICT,
            "`"
                + owner.name()
                + "` needs `"
                + name
                + "` as both "
                + input.requirement()
                + " and "
                + use.requirement()
                + ".",
            mark,
            input.conflictingUses(use));
      }
    }
  }

  void box(String member, RecordValue record) {
    if (owner.definition()) boxes.add(owner.source(), member, record);
  }

  /// Check defaults only after collecting all direct and forwarded requirements.
  void finish() {
    for (var input : inputs.values()) {
      String name = input.declaration.name().text();
      if (!input.used) {
        sources.finding(
            Code.TEMPLATE_INPUT,
            Cause.UNUSED_INPUT,
            "`" + owner.name() + "` never uses its input `" + name + "`.",
            "Use `$" + name + "` in the template or remove the input.",
            declaration(input.declaration));
      } else if (!input.uses.isEmpty()) {
        input
            .declaration
            .value()
            .ifPresent(v -> {
              check(input, v, null, owner.name(), Supply.DEFAULT);
              defaults.put(name, v);
            });
      }
    }
    boxes.checkDefaults(owner.source(), defaults, sources);
  }

  /// An unresolved call still contains written references, but has no type to infer.
  void unresolved(Block block) {
    for (var argument :
        block.call().orElseThrow().parameters().map(Parameters::items).orElse(List.of())) {
      used(argument.value().orElseThrow());
    }
  }

  /// Even a rejected argument can contain references to the caller's inputs.
  void used(Value value) {
    if (value instanceof Placeholder placeholder) {
      var input = inputs.get(placeholder.text());
      if (input != null) input.used = true;
      else
        sources.finding(
            Code.TEMPLATE_INPUT,
            Cause.UNKNOWN_INPUT,
            "`" + owner.name() + "` has no input named `" + placeholder.text() + "`.",
            "Declare `" + placeholder.text() + "` or use a declared input.",
            value(owner.source(), placeholder, "Use"));
    } else if (value instanceof ListValue list) {
      list.items().forEach(this::used);
    } else if (value instanceof RecordValue record) {
      for (var member : Shapes.members(record)) used(member.value());
    }
  }

  /// Match arguments by name before checking omitted required inputs.
  Set<Origin> call(Instance instance, TemplateInputs target) {
    var block = instance.block();
    var call = block.call().orElseThrow();
    var common = call.parameters().map(Parameters::items).orElse(List.of());
    var givenArguments = instance.arguments();
    var overridden = new LinkedHashSet<Origin>();
    var given = new LinkedHashMap<String, Name>();
    var values = new LinkedHashMap<String, Value>();
    for (int i = 0; i < givenArguments.size(); i++) {
      var parameter = givenArguments.get(i);
      String name = parameter.name().text();
      var previous = given.putIfAbsent(name, parameter.name());
      var mark = sources.mark(owner.source(), parameter.name(), "Argument");
      var input = target.inputs.get(name);
      if (previous != null || input == null) used(parameter.value().orElseThrow());
      if (previous != null
          && i >= common.size()
          && common.stream().anyMatch(p -> p.name().equals(previous))) {
        sources.finding(
            Code.TEMPLATE_OVERRIDE,
            Cause.DUPLICATE,
            "The block already gives `" + name + "` to every row. " + instance.description() + ".",
            "Remove the row argument or give `" + name + "` separately in each row.",
            mark,
            sources.mark(owner.source(), previous, "First argument"),
            sources.mark(owner.source(), block.name(), "Instance"));
      } else if (previous != null) {
        sources.finding(
            Code.TEMPLATE_ARGUMENT,
            Cause.DUPLICATE,
            "This call gives `" + name + "` twice.",
            mark,
            sources.mark(owner.source(), previous, "First argument"));
      } else if (input == null) {
        sources.finding(
            Code.TEMPLATE_ARGUMENT,
            Cause.UNKNOWN_INPUT,
            "`" + target.owner.name() + "` takes no input named `" + name + "`.",
            mark);
      } else {
        if (owner.definition() && target.defaults.get(name) instanceof WordValue word) {
          overridden.add(value(target.owner.source(), word, "Local name"));
        }
        argument(instance, target, input, parameter.value().orElseThrow());
        values.put(name, parameter.value().orElseThrow());
      }
    }
    missing(instance, target, given);
    if (!target.boxes.isEmpty()) {
      var arguments =
          new BoxConstraints.Arguments(
              owner.source(),
              sources.mark(owner.source(), call.name(), "Call"),
              values,
              target.owner.source(),
              target.defaults);
      var use = owner.definition() ? BoxConstraints.Use.DEFINITION : BoxConstraints.Use.INSTANCE;
      boxes.inherit(target.boxes, arguments, sources, use);
    }
    return overridden;
  }

  /// Missing inputs belong to the individual row when a call has named rows.
  private void missing(Instance instance, TemplateInputs target, Map<String, Name> given) {
    var call = instance.block().call().orElseThrow();
    var row = instance.row();
    for (var input : target.inputs.values()) {
      String name = input.declaration.name().text();
      if (!given.containsKey(name) && input.declaration.value().isEmpty()) {
        sources.finding(
            Code.TEMPLATE_ARGUMENT,
            Cause.MISSING,
            (instance.row() == null ? "The instance " : "")
                + instance.description()
                + (instance.row() == null ? " is made from `" : " and uses `")
                + target.owner.name()
                + "` and needs `"
                + name
                + "`.",
            "Give `" + name + "` " + input.requirement() + " in this call.",
            row == null
                ? sources.mark(owner.source(), call.name(), "Call")
                : sources.mark(owner.source(), row.name(), "Row"),
            target.declaration(input.declaration));
      }
    }
  }

  /// Forward each constraint, or infer integer uses for individual coordinates.
  private void argument(Instance instance, TemplateInputs target, Input input, Value value) {
    if (value instanceof Placeholder placeholder) {
      for (var use : input.uses) require(placeholder, use);
    } else if (value instanceof ListValue list
        && input.type == Type.POSITION
        && list.items().size() == 3
        && list.items().stream().anyMatch(Placeholder.class::isInstance)) {
      var items = list.items();
      boolean size = input.uses.stream().anyMatch(use -> use.extent() == Extent.ALL);
      for (int i = 0; i < items.size(); i++) {
        var item = items.get(i);
        if (item instanceof Placeholder placeholder) {
          var extent = size ? SizedBox.AXES.get(i) : Extent.NONE;
          require(placeholder, new Field("coordinate", Kind.INTEGER), Type.INTEGER, extent);
        } else if (!(item instanceof IntegerValue)) {
          bad(input, value, instance, target.owner.name(), Supply.ARGUMENT, input.uses.getFirst());
          return;
        }
      }
      if (size) SizedBox.positive(list, Extent.ALL, owner.source(), sources);
    } else {
      check(input, value, instance, target.owner.name(), Supply.ARGUMENT);
    }
  }

  /// Defaults and explicit arguments use different diagnostic codes.
  private enum Supply {
    DEFAULT,
    ARGUMENT
  }

  /// Validate every field constraint, even after resolving an element reference.
  private void check(
      Input input, Value value, @Nullable Instance instance, String template, Supply supply) {
    for (var use : input.uses) {
      if (!valid(use, value)) {
        if (use.field().socket().isPresent() && value instanceof WordValue word) {
          var socket = use.field().socket().orElseThrow();
          sources.finding(
              supply == Supply.DEFAULT ? Code.TEMPLATE_TYPE : Code.TEMPLATE_VALUE,
              supply == Supply.DEFAULT ? Cause.INVALID_DEFAULT : Cause.WRONG_TYPE,
              socket.unsupported(word.text()), socket.alternatives(),
              value(owner.source(), value, supply == Supply.DEFAULT ? "Default" : "Argument"),
              use.origin());
          return;
        }
        bad(input, value, instance, template, supply, use);
        return;
      }
      if (!SizedBox.positive(value, use.extent(), owner.source(), sources)) return;
      if (value instanceof WordValue word) {
        if (use.field().kind() == Kind.ELEMENT && !element(use.field(), word)) return;
        if (owner.definition() && use.field().names().isPresent()) local.accept(use, word);
      }
    }
  }

  /// Reuse ordinary literal checks for the field that requested this input.
  private boolean valid(Use use, Value value) {
    if (use.type() == Type.PROPERTY) {
      return MemberChecks.propertyValue(
              owner.source(),
              new Member(new Name(value.offset(), "property"), value),
              new ArrayList<>())
          .isPresent();
    }
    if (use.type() == Type.POSITION) return Shapes.position(value).isPresent();
    return binder.validLiteral(owner.source(), use.field(), value);
  }

  /// A literal reference must be visible where it was written.
  boolean element(Field field, WordValue word) {
    String name = binder.localElement(word.text());
    var rule = field.rule();
    var cause =
        graph.visibleElement(owner.source(), name)
            ? graph.refusal(rule, name)
            : Optional.of(Cause.UNKNOWN_ELEMENT);
    if (cause.isEmpty()) return true;
    sources.named(
        rule.requiresTarget() ? Code.ELEMENT_REFERENCE : Code.MEMBER_DEFAULT,
        cause.orElseThrow(),
        name,
        List.of(value(owner.source(), word, "Element")));
    return false;
  }

  /// Link the supplying value to the use that required a different shape.
  private void bad(
      Input input,
      Value value,
      @Nullable Instance instance,
      String template,
      Supply supply,
      Use use) {
    String name = input.declaration.name().text();
    String expected = input.requirement();
    String literal = input.type == Type.POSITION ? "three integers in brackets" : expected;
    if (supply == Supply.DEFAULT) {
      sources.finding(
          Code.TEMPLATE_TYPE,
          Cause.INVALID_DEFAULT,
          "The default for `" + name + "` in `" + template + "` must be " + expected + ".",
          "Supply " + literal + " or remove the default.",
          value(owner.source(), value, "Default"),
          use.origin());
    } else {
      var supplied = java.util.Objects.requireNonNull(instance);
      sources.finding(
          Code.TEMPLATE_VALUE,
          Cause.WRONG_TYPE,
          (supplied.row() == null ? "The instance " : "")
              + supplied.description()
              + " gives `"
              + name
              + "` "
              + Type.describe(value)
              + ", but `"
              + template
              + "` needs "
              + expected
              + ".",
          "Write " + literal + ".",
          value(owner.source(), value, "Argument"),
          use.origin());
    }
  }
}
