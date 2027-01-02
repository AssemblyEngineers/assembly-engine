package org.assemblyengine.engine.language;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiConsumer;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Origin;
import org.assemblyengine.engine.language.BuiltIn.Field;
import org.assemblyengine.engine.language.BuiltIn.Kind;
import org.assemblyengine.engine.language.TemplateGraph.Written;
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

/// Each definition retains the requirements of its written uses and of the calls it forwards to.
final class TemplateInputs {
  enum Type {
    INTEGER("a whole number"), NUMBER("a number"), WORD("a word"), STRING("a string"),
    POSITION("a position"), PROPERTY("a word or a whole number"), INVALID("a literal input");

    final String description;

    Type(String description) {
      this.description = description;
    }

    static Type of(Field field) {
      return switch (field.kind()) {
        case INTEGER, LANGUAGE_VERSION, WORLD_FORMAT -> INTEGER;
        case NUMBER -> NUMBER;
        case ELEMENT, NAME, SLOT, ADOPTION, LOOK, CHOICE -> WORD;
        case RESOURCE_ID, DATA_FILE, KIT_DATA_FILE, STRING -> STRING;
        case POINT -> POSITION;
        default -> INVALID;
      };
    }

    static String describe(Value value) {
      if (value instanceof IntegerValue) return INTEGER.description;
      if (value instanceof NumberValue) return NUMBER.description;
      if (value instanceof StringValue) return STRING.description;
      if (value instanceof WordValue) return WORD.description;
      return value instanceof ListValue ? "a list" : "a record";
    }

    boolean admits(Type other) {
      return this == other || this == NUMBER && other == INTEGER
          || this == PROPERTY && (other == INTEGER || other == WORD);
    }
  }

  record Use(Field field, Type type, Origin origin) {}

  static final class Input {
    final Parameter declaration;
    final List<Use> uses = new ArrayList<>();
    private Type type;
    private List<String> choices = List.of();
    private boolean used;

    Input(Parameter declaration) {
      this.declaration = declaration;
    }

    boolean require(Use use) {
      used = true;
      Type next = use.type();
      if (next == Type.INVALID || type != null && !type.admits(next) && !next.admits(type)) {
        return false;
      }
      if (type == null || type.admits(next)) type = next;
      if (!use.field().choices().isEmpty()) {
        var allowed = use.field().choices();
        if (!choices.isEmpty()) allowed = choices.stream().filter(allowed::contains).toList();
        if (allowed.isEmpty()) return false;
        choices = allowed;
      }
      uses.add(use);
      return true;
    }
  }

  private final TemplateGraph graph;
  private final TemplateSources sources;
  private final Binder binder;
  private final Written owner;
  private final BiConsumer<Field, WordValue> local;
  private final Map<String, Input> inputs = new LinkedHashMap<>();

  TemplateInputs(TemplateGraph graph, Binder binder, Written owner, BiConsumer<Field, WordValue> local) {
    this.graph = graph;
    this.sources = graph.sources;
    this.binder = binder;
    this.owner = owner;
    this.local = local;
    for (var parameter : parameters(owner.block().declaration().flatMap(d -> d.parameters()))) {
      String name = parameter.name().text();
      var first = inputs.putIfAbsent(name, new Input(parameter));
      if (first != null) {
        sources.finding(Code.TEMPLATE_INPUT, Cause.DUPLICATE_INPUT,
            "`" + owner.name() + "` declares `" + name + "` twice.",
            declaration(parameter), declaration(first.declaration));
      }
    }
  }

  static List<Parameter> parameters(Optional<Parameters> parameters) {
    return parameters.map(Parameters::items).orElse(List.of());
  }

  private Origin declaration(Parameter parameter) {
    return sources.mark(owner.source(), parameter.name(), "Input");
  }

  private Origin value(SourceText source, Value value, String label) {
    return new Origin(label, sources.range(source, value.offset()));
  }

  void require(Placeholder placeholder, Field field, Type type) {
    require(placeholder, new Use(field, type, value(owner.source(), placeholder, "Use")));
  }

  private void require(Placeholder placeholder, Use use) {
    String name = placeholder.text();
    var input = inputs.get(name);
    var mark = value(owner.source(), placeholder, "Use");
    if (input == null) {
      sources.finding(Code.TEMPLATE_INPUT, Cause.UNKNOWN_INPUT,
          "`" + owner.name() + "` has no input named `" + name + "`.", mark);
    } else if (!input.require(use)) {
      if (input.uses.isEmpty()) {
        sources.finding(Code.TEMPLATE_TYPE, Cause.CONFLICT,
            "`" + name + "` cannot supply a whole record or list.", mark);
      } else {
        sources.finding(Code.TEMPLATE_TYPE, Cause.CONFLICT,
            "`" + owner.name() + "` needs `" + name + "` as both "
                + input.type.description + " and " + use.type().description + ".",
            mark, input.uses.getFirst().origin());
      }
    }
  }

  void finish() {
    for (var input : inputs.values()) {
      String name = input.declaration.name().text();
      if (!input.used) {
        sources.finding(Code.TEMPLATE_INPUT, Cause.UNUSED_INPUT,
            "`" + owner.name() + "` never uses its input `" + name + "`.",
            declaration(input.declaration));
      } else if (!input.uses.isEmpty()) {
        input.declaration.value().ifPresent(v -> check(input, v, owner.name(), owner.name(), true));
      }
    }
  }

  /// An unresolved call still contains written references, but has no type to infer.
  void unresolved(Block block) {
    for (var argument : parameters(block.call().orElseThrow().parameters())) {
      used(argument.value().orElseThrow());
    }
  }

  private void used(Value value) {
    if (value instanceof Placeholder placeholder) {
      var input = inputs.get(placeholder.text());
      if (input != null) input.used = true;
      else sources.finding(Code.TEMPLATE_INPUT, Cause.UNKNOWN_INPUT,
          "`" + owner.name() + "` has no input named `" + placeholder.text() + "`.",
          value(owner.source(), placeholder, "Use"));
    } else if (value instanceof ListValue list) {
      list.items().forEach(this::used);
    } else if (value instanceof RecordValue record) {
      for (var member : Shapes.members(record)) used(member.value());
    }
  }

  void call(Block block, TemplateInputs target) {
    var call = block.call().orElseThrow();
    var given = new LinkedHashMap<String, Name>();
    for (var parameter : parameters(call.parameters())) {
      String name = parameter.name().text();
      var previous = given.putIfAbsent(name, parameter.name());
      var mark = sources.mark(owner.source(), parameter.name(), "Argument");
      var input = target.inputs.get(name);
      if (previous != null || input == null) used(parameter.value().orElseThrow());
      if (previous != null) {
        sources.finding(Code.TEMPLATE_ARGUMENT, Cause.DUPLICATE, "This call gives `" + name + "` twice.",
            mark, sources.mark(owner.source(), previous, "First argument"));
      } else if (input == null) {
        sources.finding(Code.TEMPLATE_ARGUMENT, Cause.UNKNOWN_INPUT,
            "`" + target.owner.name() + "` takes no input named `" + name + "`.", mark);
      } else {
        argument(block, target, input, parameter.value().orElseThrow());
      }
    }
    for (var input : target.inputs.values()) {
      String name = input.declaration.name().text();
      if (!given.containsKey(name) && input.declaration.value().isEmpty()) {
        sources.finding(Code.TEMPLATE_ARGUMENT, Cause.MISSING,
            "The instance `" + block.name().text() + "` is made from `" + target.owner.name()
                + "` and needs `" + name + "`.",
            sources.mark(owner.source(), call.name(), "Call"), target.declaration(input.declaration));
      }
    }
  }

  private void argument(Block block, TemplateInputs target, Input input, Value value) {
    if (value instanceof Placeholder placeholder) {
      for (var use : input.uses) require(placeholder, use);
    } else if (value instanceof ListValue list && input.type == Type.POSITION
        && list.items().size() == 3 && list.items().stream().anyMatch(Placeholder.class::isInstance)) {
      for (var item : list.items()) {
        if (item instanceof Placeholder placeholder) {
          require(placeholder, new Field("coordinate", Kind.INTEGER), Type.INTEGER);
        } else if (!(item instanceof IntegerValue)) {
          bad(input, value, block.name().text(), target.owner.name(), false, input.uses.getFirst());
          return;
        }
      }
    } else {
      check(input, value, block.name().text(), target.owner.name(), false);
    }
  }

  private void check(Input input, Value value, String instance, String template, boolean defaultValue) {
    boolean checkedElement = false;
    for (var use : input.uses) {
      if (!valid(use, value)) {
        bad(input, value, instance, template, defaultValue, use);
        return;
      }
      if (value instanceof WordValue word) {
        if (!checkedElement && use.field().kind() == Kind.ELEMENT) {
          element(word);
          checkedElement = true;
        }
        if (owner.definition() && use.field().names().isPresent()) local.accept(use.field(), word);
      }
    }
  }

  private boolean valid(Use use, Value value) {
    if (use.type() == Type.PROPERTY) {
      return MemberChecks.propertyValue(owner.source(),
          new Member(new Name(value.offset(), "property"), value), new ArrayList<>()).isPresent();
    }
    if (use.type() == Type.POSITION) return Shapes.position(value).isPresent();
    return binder.validLiteral(owner.source(), use.field(), value);
  }

  void element(WordValue word) {
    String name = binder.localElement(word.text());
    if (!graph.visibleElement(owner.source(), name)) {
      sources.named(Code.MEMBER_DEFAULT, Cause.UNKNOWN_ELEMENT, name,
          List.of(value(owner.source(), word, "Element")));
    }
  }

  private void bad(Input input, Value value, String instance, String template, boolean defaultValue, Use use) {
    String name = input.declaration.name().text();
    String expected = use.type().description;
    if (!use.field().choices().isEmpty()) expected = "one of " + String.join(", ", use.field().choices());
    if (defaultValue) {
      sources.finding(Code.TEMPLATE_TYPE, Cause.INVALID_DEFAULT,
          "The default for `" + name + "` in `" + template + "` must be " + expected + ".",
          value(owner.source(), value, "Default"), use.origin());
    } else {
      sources.finding(Code.TEMPLATE_VALUE, Cause.WRONG_TYPE,
          "The instance `" + instance + "` gives `" + name + "` " + Type.describe(value)
              + ", but `" + template + "` needs " + expected + ".",
          value(owner.source(), value, "Argument"), use.origin());
    }
  }
}
