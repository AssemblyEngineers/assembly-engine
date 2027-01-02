package org.assemblyengine.engine.solve;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.SocketFacts;
import org.assemblyengine.engine.editor.EditorResult.Element;
import org.assemblyengine.engine.editor.EditorResult.Kind;
import org.assemblyengine.engine.editor.EditorResult.SolvedBinding;
import org.assemblyengine.engine.language.syntax.Numbers;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.ReferencePlace.Input;
import org.assemblyengine.extension.api.ReferencePlace.Path;
import org.assemblyengine.extension.api.ReferencePlace.Projection;
import org.assemblyengine.extension.api.ReferencePlace.SettingSource;
import org.assemblyengine.extension.api.ReferencePlace.Source;

/// Resolve only declared paths. Every visited element and record must account for all its populated
/// references, even when the calculation would ignore that branch.
record ReferenceInputs(SolvedBinding binding, String owner) {
  /// The finite tree, rather than the element graph, controls recursion and repetitions.
  Projection project(Kind kind, Element element, List<Path> paths) {
    if (!binding.uses().contains(kind.component())) throw SolveInputs.invalid();
    var declarations = new LinkedHashMap<String, LinkDeclaration>();
    var values = new LinkedHashMap<String, JsonValue>();
    var facts = new LinkedHashMap<String, JsonObject>();
    kind.members()
        .forEach((name, type) -> {
          if (type.equals("DATA_FILE")) return;
          declarations.put(name, LinkDeclaration.member(kind, name, ""));
          var written = element.members().get(name);
          if (written != null) values.put(name, written.value());
          facts.put(name, kind.presentation().member(name).facts());
        });
    var scope = new Scope(kind, declarations, values, facts);
    return new Projection(Optional.of(new Name(element.name())), scope.inputs(paths));
  }

  /// One element or one record, with its own declarations, written values and fallback facts.
  private final class Scope {
    private final Kind kind;
    private final Map<String, LinkDeclaration> declarations;
    private final Map<String, JsonValue> values;
    private final Map<String, JsonObject> facts;

    /// A record shares the component and its settings with its containing element.
    Scope(
        Kind kind,
        Map<String, LinkDeclaration> declarations,
        Map<String, JsonValue> values,
        Map<String, JsonObject> facts) {
      this.kind = kind;
      this.declarations = declarations;
      this.values = values;
      this.facts = facts;
    }

    /// Check uncovered references before projecting the requested values.
    Map<String, Input> inputs(List<Path> paths) {
      var names = paths.stream().filter(path -> !path.setting()).map(Path::name).toList();
      declarations.forEach((name, member) -> {
        if (!names.contains(name))
          uncovered(
              member,
              values.getOrDefault(name, JsonNull.NULL),
              Objects.requireNonNull(facts.get(name)));
      });
      var result = new LinkedHashMap<String, Input>();
      for (var path : paths) {
        if (result.put(path.name(), input(path)) != null) throw SolveInputs.invalid();
      }
      return result;
    }

    /// Resolve the effective value before converting it to the declared API type.
    private Input input(Path path) {
      String name = path.name();
      if (path.setting()) return setting(path, name);
      var member = Objects.requireNonNull(declarations.get(name));
      if (!path.type().name().equals(member.type())) throw SolveInputs.invalid();
      var value = values.get(name);
      Source source = Source.WRITTEN;
      if (value == null) {
        if (!member.optional()) throw SolveInputs.invalid();
        var fallback = Objects.requireNonNull(facts.get(name)).members();
        if (fallback.get("inherits") instanceof JsonString(String inherited)) {
          return setting(path, inherited);
        }
        value = fallback.get("default");
        source = Source.DEFAULT;
      }
      if (value == null) return omission(path);
      member.validate(value);
      return input(path, member, value, source, Optional.empty());
    }

    /// An inherited choice uses the member's order, which can differ from the setting's.
    private Input setting(Path path, String name) {
      boolean inherited = !path.setting();
      var group = group(kind.component(), name, path.type());
      var setting = new SettingSource(group.component(), new Name(group.name()), new Name(name));
      var written = writtenSetting(group, name);
      var value =
          written.isPresent()
              ? written.orElseThrow()
              : group.presentation().member(name).facts().members().get("default");
      if (value == null) {
        if (inherited || !group.optional().contains(name)) throw SolveInputs.invalid();
        if (!path.omissionAllowed()) throw SolveInputs.invalid();
        return new Input(Source.OMITTED, List.of(), Optional.of(setting));
      }
      var choices = group.choices().getOrDefault(name, List.of());
      var declaration =
          new LinkDeclaration(
              name,
              path.type().name(),
              group.optional().contains(name),
              choices,
              SocketFacts.from(group.presentation().member(name).facts()).map(SavedChoice::identity),
              List.of(),
              JsonNull.NULL,
              JsonNull.NULL);
      declaration.validate(value);
      if (inherited) declaration = Objects.requireNonNull(declarations.get(path.name()));
      declaration.validate(value);
      var source = written.isPresent() ? Source.WRITTEN : Source.DEFAULT;
      if (inherited) source = written.isPresent() ? Source.SETTING : Source.SETTING_DEFAULT;
      return input(path, declaration, value, source, Optional.of(setting));
    }

    private Input input(Path path, LinkDeclaration member, JsonValue value, Source source,
        Optional<SettingSource> setting) {
      var word = path.type() == Member.Type.CHOICE
          ? Optional.of(new Name(LinkDeclaration.word(value))) : Optional.<Name>empty();
      return new Input(source, convert(path, member, value), setting, word);
    }

    /// List entries and referents retain their exact order, including repeated names.
    private List<?> convert(Path path, LinkDeclaration member, JsonValue value) {
      var entries =
          switch (path.type()) {
            case INTEGER -> List.of(LinkDeclaration.integer(value));
            case NUMBER -> List.of(number(value));
            case CHOICE -> member.socket().isPresent()
                ? List.of(new Name(LinkDeclaration.word(value)))
                : List.of(member.choices().indexOf(LinkDeclaration.text(value)));
            case RESOURCE_ID -> List.of(LinkDeclaration.text(value));
            case NAME -> List.of(new Name(LinkDeclaration.word(value)));
            case BOX -> List.of(SolveInputs.spatialBox(SolveInputs.boundBox((JsonObject) value)));
            case POSITIONS ->
                LinkDeclaration.array(value).stream().map(SolveInputs::position).toList();
            case INTEGERS ->
                LinkDeclaration.array(value).stream().map(LinkDeclaration::integer).toList();
            case ELEMENT -> List.of(reference(path, LinkDeclaration.word(value)));
            case ELEMENTS ->
                LinkDeclaration.words(value).stream().map(name -> reference(path, name)).toList();
            case RECORDS ->
                LinkDeclaration.array(value).stream()
                    .map(record -> record(path, member, (JsonObject) record))
                    .toList();
            case DATA_FILE -> throw SolveInputs.invalid();
          };
      if (entries.isEmpty() && !path.emptyAllowed()) throw SolveInputs.invalid();
      return entries;
    }

    /// Project each record independently, including the fallback facts for its omitted fields.
    private Projection record(Path path, LinkDeclaration member, JsonObject record) {
      var fields = new LinkedHashMap<String, LinkDeclaration>();
      var fieldFacts = new LinkedHashMap<String, JsonObject>();
      var presentation = kind.presentation().member(member.name()).fields();
      for (var field : member.fields()) {
        fields.put(field.name(), field);
        fieldFacts.put(
            field.name(),
            presentation.getOrDefault(field.name(), EditorResult.MemberPresentation.EMPTY.facts()));
      }
      var scope = new Scope(kind, fields, record.members(), fieldFacts);
      return new Projection(Optional.empty(), scope.inputs(path.children()));
    }

    /// A missing optional reference and an empty list name nothing. A default can still name an
    /// element, including when its member was omitted.
    private static void uncovered(LinkDeclaration member, JsonValue value, JsonObject facts) {
      switch (member.type()) {
        case "ELEMENT" -> {
          if (value != JsonNull.NULL
              || !member.optional()
              || facts.members().containsKey("default")) throw SolveInputs.invalid();
        }
        case "ELEMENTS" -> {
          if (value == JsonNull.NULL ? !member.optional() : !LinkDeclaration.array(value).isEmpty())
            throw SolveInputs.invalid();
        }
        case "RECORDS" -> {
          if (value == JsonNull.NULL) {
            if (!member.optional()) throw SolveInputs.invalid();
            return;
          }
          member.validate(value);
          for (var record : LinkDeclaration.array(value)) {
            var fields = ((JsonObject) record).members();
            for (var field : member.fields()) {
              uncovered(
                  field,
                  fields.getOrDefault(field.name(), JsonNull.NULL),
                  EditorResult.MemberPresentation.EMPTY.facts());
            }
          }
        }
        default -> {}
      }
    }
  }

  /// A reference resolves to exactly one current element of the declared kind in the owner's
  /// transitive scope. An ambiguous name cannot be resolved by picking the first match.
  private Projection reference(Path path, String name) {
    var target = path.target().orElseThrow();
    if (!owner.equals(target.component())
        && !binding.requires().getOrDefault(owner, List.of()).contains(target.component())) {
      throw SolveInputs.invalid();
    }
    var elements = binding.elements().stream().filter(e -> e.name().equals(name)).toList();
    if (elements.size() != 1) throw SolveInputs.invalid();
    var element = elements.getFirst();
    if (!element.component().equals(target.component()) || !element.kind().equals(target.kind()))
      throw SolveInputs.invalid();
    var kinds =
        binding.metadata().kinds().stream()
            .filter(k -> k.component().equals(target.component()) && k.name().equals(target.kind()))
            .toList();
    if (kinds.size() != 1) throw SolveInputs.invalid();
    return project(kinds.getFirst(), element, path.children());
  }

  /// A competing settings group in use cannot supply a reliable value.
  private EditorResult.Group group(String component, String name, Member.Type type) {
    var groups =
        binding.metadata().groups().stream().filter(g -> g.component().equals(component)).toList();
    if (groups.size() != 1) throw SolveInputs.invalid();
    var group = groups.getFirst();
    if (!type.name().equals(group.members().get(name))) throw SolveInputs.invalid();
    var active =
        binding.metadata().groups().stream()
            .filter(g -> g.name().equals(group.name()) && binding.uses().contains(g.component()))
            .count();
    if (active != 1) throw SolveInputs.invalid();
    return group;
  }

  /// A written setting wins over a registered default.
  private Optional<JsonValue> writtenSetting(EditorResult.Group group, String name) {
    var blocks =
        binding.settings().stream().filter(block -> block.group().equals(group.name())).toList();
    if (blocks.isEmpty()) return Optional.empty();
    if (blocks.size() != 1 || !blocks.getFirst().component().equals(group.component()))
      throw SolveInputs.invalid();
    return Optional.ofNullable(blocks.getFirst().members().get(name))
        .map(EditorResult.Value::value);
  }

  private static Input omission(Path path) {
    if (!path.omissionAllowed()) throw SolveInputs.invalid();
    return new Input(Source.OMITTED, List.of());
  }

  private static Rational number(JsonValue value) {
    var reduced = Numbers.reduced(LinkDeclaration.text(value)).orElseThrow();
    return new Rational(
        reduced.numerator().longValueExact(), reduced.denominator().longValueExact());
  }
}
