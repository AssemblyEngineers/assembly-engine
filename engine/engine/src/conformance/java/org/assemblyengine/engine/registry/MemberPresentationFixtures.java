package org.assemblyengine.engine.registry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.MemberPresentationCases;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.plan.core.Conditions;
import org.assemblyengine.engine.schema.Tree;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.PartKind;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.lowering.Lowerer;

/// Translates fixture declarations into the same registration calls as a component.
public final class MemberPresentationFixtures {
  private MemberPresentationFixtures() {}

  /// An input shared by the member presentation cases.
  public static Path base(String name) {
    return MemberPresentationCases.base().resolve(name);
  }

  /// Reads a fixture's JSON without interpreting any result values.
  public static Tree read(Path path) throws IOException {
    ReadResult result = CanonicalJson.readValue(Files.readAllBytes(path));
    JsonValue value =
        assertInstanceOf(ReadResult.Accepted.class, result, path + ": " + result).value();
    return Tree.of(value, Cause.INVALID_MEMBER_PRESENTATION, path.toString());
  }

  /// Reads design words in their authored order.
  public static List<String> words(Tree array) {
    return array.array().stream().map(Tree::string).toList();
  }

  /// Makes an API declaration, including deliberately invalid registration inputs.
  public static Member declaration(Tree entry) {
    var name = new Name(entry.member("name").string());
    String typeName = entry.member("type").string();
    // SLOT is a kernel type. An extension can attempt to declare its reserved name, not its type.
    var type = typeName.equals("SLOT") ? Member.Type.ELEMENT : Member.Type.valueOf(typeName);
    var presence =
        entry.optional("optional").map(Tree::bool).orElse(false)
            ? Member.Presence.OPTIONAL
            : Member.Presence.REQUIRED;
    var words = entry.optional("words").map(MemberPresentationFixtures::words).orElse(List.of());
    var fields =
        entry.optional("fields").map(MemberPresentationFixtures::declarations).orElse(List.of());
    return new Member(name, type, presence, words, fields);
  }

  private static List<Member> declarations(Tree entries) {
    return entries.array().stream().map(MemberPresentationFixtures::declaration).toList();
  }

  private static Member member(String name, List<Member> scope) {
    return scope.stream()
        .filter(member -> member.name().text().equals(name))
        .findFirst()
        .orElseThrow(() -> new AssertionError("unknown fixture declaration: " + name));
  }

  private static MemberPresentation.Declaration attachment(Tree entry, List<Member> scope) {
    String name = entry.member("name").string();
    // A missing member or field must reach the recorder as an unmatched declaration.
    Member declared =
        entry
            .optional("declaration")
            .map(MemberPresentationFixtures::declaration)
            .orElseGet(() ->
                scope.stream()
                    .filter(candidate -> candidate.name().text().equals(name))
                    .findFirst()
                    .orElseGet(() -> Member.required(new Name(name), Member.Type.INTEGER)));
    return new MemberPresentation.Declaration(
        declared,
        entry
            .optional("facts")
            .map(MemberPresentationFixtures::facts)
            .orElseGet(() -> MemberPresentation.builder().build()),
        entry
            .optional("fields")
            .map(fields -> attachments(fields, declared.fields()))
            .orElse(List.of()));
  }

  private static List<MemberPresentation.Declaration> attachments(
      Tree entries, List<Member> scope) {
    return entries.array().stream().map(entry -> attachment(entry, scope)).toList();
  }

  /// Makes the presentation of a kind or a group of settings from its fixture entry.
  static MemberPresentation.Kind presentation(Tree input, List<Member> scope) {
    var members =
        input.optional("members").map(array -> attachments(array, scope)).orElse(List.of());
    var groups =
        input.optional("groups").stream()
            .flatMap(array -> array.array().stream())
            .map(group ->
                new MemberPresentation.Group(
                    new Name(group.member("id").string()), group.member("label").string()))
            .toList();
    return new MemberPresentation.Kind(members, groups);
  }

  private static MemberPresentation facts(Tree facts) {
    var builder = MemberPresentation.builder();
    facts.optional("label").map(Tree::string).ifPresent(builder::label);
    facts.optional("singular").map(Tree::string).ifPresent(builder::singular);
    facts.optional("description").map(Tree::string).ifPresent(builder::description);
    facts.optional("unit").map(Tree::string).ifPresent(builder::unit);
    facts.optional("group").map(Tree::string).map(Name::new).ifPresent(builder::group);
    facts
        .optional("choices")
        .ifPresent(array ->
            array
                .array()
                .forEach(choice ->
                    builder.choice(
                        new MemberPresentation.Choice(
                            choice.member("word").string(),
                            choice.optional("label").map(Tree::string),
                            choice.optional("description").map(Tree::string)))));

    facts.optional("default").ifPresent(value -> defaultValue(builder, value));
    facts
        .optional("minimum")
        .ifPresent(value -> {
          if (value.value() instanceof JsonInteger integer) builder.minimum(integer.value());
          else builder.minimum(number(value.string()));
        });
    facts
        .optional("maximum")
        .ifPresent(value -> {
          if (value.value() instanceof JsonInteger integer) builder.maximum(integer.value());
          else builder.maximum(number(value.string()));
        });

    facts
        .optional("appliesWhen")
        .ifPresent(
            condition -> builder.appliesWhen(controller(condition), conditionWords(condition)));
    facts
        .optional("closedWhen")
        .ifPresent(
            condition -> builder.closedWhen(controller(condition), conditionWords(condition)));
    if (facts.optional("footprint").map(Tree::bool).orElse(false)) builder.footprint();
    facts
        .optional("coordinate")
        .ifPresent(axis -> {
          assertEquals("y", axis.string(), "the only coordinate is y");
          builder.coordinate(MemberPresentation.Coordinate.Y);
        });
    facts.optional("inherits").map(Tree::string).map(Name::new).ifPresent(builder::inherits);
    return builder.build();
  }

  private static void defaultValue(MemberPresentation.Builder builder, Tree value) {
    if (value.value() instanceof JsonInteger integer) {
      builder.defaultValue(integer.value());
    } else if (value.string().matches("-?[0-9]+(/[0-9]+)?")) {
      builder.defaultValue(number(value.string()));
    } else {
      builder.defaultValue(value.string());
    }
  }

  private static Rational number(String value) {
    String[] parts = value.split("/", -1);
    return new Rational(Long.parseLong(parts[0]), parts.length == 1 ? 1 : Long.parseLong(parts[1]));
  }

  private static Name controller(Tree condition) {
    return new Name(condition.member("member").string());
  }

  private static String[] conditionWords(Tree condition) {
    return words(condition.member("words")).toArray(String[]::new);
  }

  /// Whether to attach the authored facts when running ordinary lowering.
  public enum Presentation {
    ANNOTATED,
    BARE
  }

  /// Reads the catalog declaration for a named component kind.
  public static Definition kind(Tree catalog, String component, String name, Presentation mode) {
    Tree declaration = catalog.member(component).member(name);
    List<Member> members =
        declaration.member("members").array().stream()
            .map(MemberPresentationFixtures::declaration)
            .toList();
    boolean part = declaration.optional("part").map(Tree::bool).orElse(false);
    var facts =
        mode == Presentation.ANNOTATED
            ? declaration
                .optional("presentation")
                .map(entry -> presentation(entry, members))
                .orElseGet(() -> new MemberPresentation.Kind(List.of(), List.of()))
            : new MemberPresentation.Kind(List.of(), List.of());
    return new Definition(component, name, part, members, facts);
  }

  static Definition attempt(Tree catalog, Tree input) {
    String component = input.optional("component").map(Tree::string).orElse("fixture.presentation");
    String name = input.optional("kind").map(Tree::string).orElse("profile");
    var base = kind(catalog, component, name, Presentation.BARE);
    List<Member> members =
        input
            .optional("declarations")
            .map(array ->
                array.array().stream().map(MemberPresentationFixtures::declaration).toList())
            .orElse(base.members());
    return new Definition(component, name, base.part(), members, presentation(input, members));
  }

  /// A kind and its authored presentation, before registration.
  public record Definition(
      String component,
      String name,
      boolean part,
      List<Member> members,
      MemberPresentation.Kind presentation) {
    /// Finds a member or a field of that member by its fixture path.
    public Member declaration(String path) {
      String[] names = path.split("\\.", -1);
      Member parent = member(names[0], members);
      return switch (names.length) {
        case 1 -> parent;
        case 2 -> member(names[1], parent.fields());
        default -> throw new AssertionError("not a member or field: " + path);
      };
    }

    Recorder register(Lowerer lowerer) {
      var recorder = new Recorder(component.substring(component.lastIndexOf('.') + 1));
      if (part) {
        recorder.partKind(
            new PartKind(new Name(name), members, _ -> Map.of()).withPresentation(presentation));
      } else {
        recorder.elementKind(
            new ElementKind(new Name(name), members, List.of(), List.of(), lowerer)
                .withPresentation(presentation));
      }
      recorder.close();
      return recorder;
    }

    /// Registers the kind and exposes the accepted declaration to the binder.
    public Loaded load(Lowerer lowerer) {
      Recorder recorder = register(lowerer);
      assertEquals(List.of(), List.copyOf(recorder.refused()), component + "/" + name);
      var accepted = assertInstanceOf(Recorder.Kind.class, recorder.accepted().get(name), name);
      Lowers guarded =
          switch (accepted.lowers()) {
            case Lowers.Forms forms ->
                new Lowers.Forms(TestGuards.lowerer(forms.lowerer()), forms.requiresEmptyForms());
            case Lowers.Parts parts -> new Lowers.Parts(TestGuards.partLowerer(parts.lowerer()));
            case Lowers.DataOnly dataOnly -> dataOnly;
          };
      var registration =
          new Registration(
              name,
              component,
              accepted.members(),
              accepted.features(),
              accepted.reads(),
              guarded,
              recorder.roles(),
              accepted.presentation());

      return new Loaded(
          List.of(registration),
          List.of(component),
          List.of(),
          Conditions.NONE,
          List.of(),
          List.of(),
          Map.of(),
          Map.of(),
          Map.of(),
          Optional.empty(),
          Map.of());
    }
  }
}
