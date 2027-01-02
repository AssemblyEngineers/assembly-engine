package org.assemblyengine.engine.language.explain;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.EditorResult.Field;
import org.assemblyengine.engine.editor.EditorResult.Group;
import org.assemblyengine.engine.editor.EditorResult.Kind;
import org.assemblyengine.engine.editor.EditorResult.LocalNames;
import org.assemblyengine.engine.editor.EditorResult.MemberPresentation;
import org.assemblyengine.engine.editor.EditorResult.NameRule;
import org.assemblyengine.engine.language.Binder;
import org.assemblyengine.engine.language.BuiltIn;
import org.assemblyengine.extension.api.NestedBlock;
import org.jspecify.annotations.Nullable;

/// Turns the declarations of the kinds a world can use into the entries of the guide.
final class GuideKinds {
  private static final String SETTINGS = BuiltIn.SETTINGS.type();
  private static final String OPTIONAL = "Optional. ";

  private GuideKinds() {}

  /// What a design has to do with a member.
  enum Presence {
    REQUIRED,
    OPTIONAL,
    /// A solver writes the member, so a design never does.
    SOLVED
  }

  /// Whether the author of the kind wrote its example.
  enum Origin {
    DECLARED,
    PATTERN
  }

  /// One word a member accepts.
  record Choice(String word, String description) {}

  /// One member of a kind, or one field of a record.
  ///
  /// @param write how to write a value, with its limits
  /// @param unwritten what holds when the member is left out, or nothing when that isn't declared
  /// @param notes when the member applies and what it may name, a sentence each
  record Member(
      String name,
      String type,
      Presence presence,
      String write,
      Optional<String> unwritten,
      Optional<String> description,
      List<Choice> choices,
      List<String> notes,
      List<Member> fields) {}

  /// One kind, or one group of settings.
  ///
  /// @param word the word a design starts the block with
  /// @param group the name of a settings group, which its block has to have
  /// @param component the extension that declares it, or nothing for a kind every world has
  record Entry(
      String word,
      Optional<String> group,
      Optional<String> component,
      Optional<String> summary,
      List<Member> members,
      List<String> notes,
      String example,
      Origin origin) {
    /// How a reader names it.
    String title() {
      return group.map(name -> word + " " + name).orElse(word);
    }
  }

  /// The kinds that every world has.
  static List<Entry> builtIn() {
    var entries = new ArrayList<Entry>();
    for (BuiltIn kind : BuiltIn.values()) {
      KernelDocs.block(kind.type()).ifPresent(docs -> entries.add(builtIn(kind.type(), docs)));
    }
    return List.copyOf(entries);
  }

  /// The kinds and then the settings of each extension in use, in the order of its declarations.
  static List<Entry> declared(EditorResult.Metadata metadata, Set<String> components) {
    var entries = new ArrayList<Entry>();
    for (String component : components) {
      metadata.kinds().stream()
          .filter(kind -> kind.component().equals(component))
          .map(GuideKinds::declared)
          .forEach(entries::add);
      metadata.groups().stream()
          .filter(group -> group.component().equals(component))
          .map(GuideKinds::settings)
          .forEach(entries::add);
    }
    return List.copyOf(entries);
  }

  /// The mark in front of an optional member is dropped, since the guide marks the required ones.
  private static Entry builtIn(String kind, KernelDocs.Block docs) {
    Set<String> optional = Binder.editorOptionalMembers(kind);
    var members = new ArrayList<Member>();
    Binder.editorMembers(kind)
        .forEach((name, type) -> {
          String written = docs.members().get(name);
          String text =
              written != null && written.startsWith(OPTIONAL)
                  ? written.substring(OPTIONAL.length())
                  : written;
          members.add(
              member(
                  new Declared(name, type, optional.contains(name), List.of(), null, NameRule.NONE),
                  MemberPresentation.EMPTY,
                  text,
                  List.of()));
        });
    // The editor's text sends its reader to the hover for the members of a group.
    String summary =
        kind.equals(SETTINGS)
            ? "Holds the settings of one group that an extension declares. Its name is the group's,"
                + " and an assembly has at most one block for a group."
            : docs.summary();
    return new Entry(
        kind,
        Optional.empty(),
        Optional.empty(),
        Optional.of(summary),
        members,
        List.of(),
        docs.example(),
        Origin.DECLARED);
  }

  /// The author's own example wins over the pattern.
  private static Entry declared(Kind kind) {
    Set<String> solved = kind.solved().orElse(Set.of());
    var members = new ArrayList<Member>();
    kind.members()
        .forEach((name, type) -> {
          MemberPresentation facts = kind.presentation().member(name);
          var declared =
              new Declared(
                  name,
                  type,
                  kind.optional().contains(name),
                  kind.choices().getOrDefault(name, List.of()),
                  kind.names().get(name),
                  kind.rules().getOrDefault(name, NameRule.NONE));
          Member member =
              member(
                  declared,
                  facts,
                  MemberHelp.legacyDescription(kind, name).orElse(null),
                  kind.fields().getOrDefault(name, List.of()));
          members.add(
              solved.contains(name)
                  ? solvedMember(member)
                  : kind.namedDefault(name)
                      .map(value -> type.equals("DATA_FILE") ? quoted(value) : value)
                      .map(value -> withDefault(member, value))
                      .orElse(member));
        });
    var notes = new ArrayList<String>();
    kind.nestedBlocks().stream().map(GuideKinds::nested).forEach(notes::add);
    kind.reads().stream().map(read -> sentence(HoverDocs.readText(read))).forEach(notes::add);
    Optional<String> example = kind.docs().flatMap(EditorResult.KindDocs::example);
    return new Entry(
        kind.name(),
        Optional.empty(),
        Optional.of(kind.component()),
        kind.docs().map(EditorResult.KindDocs::summary),
        members,
        notes,
        example.orElseGet(() -> pattern(kind.name(), "<name>", members)),
        example.isPresent() ? Origin.DECLARED : Origin.PATTERN);
  }

  /// The name of the block is fixed by the group, so the pattern has it and no placeholder.
  private static Entry settings(Group group) {
    var members = new ArrayList<Member>();
    group
        .members()
        .forEach((name, type) ->
            members.add(
                member(
                    new Declared(
                        name,
                        type,
                        group.optional().contains(name),
                        group.choices().getOrDefault(name, List.of()),
                        null,
                        NameRule.NONE),
                    group.presentation().member(name),
                    null,
                    group.fields().getOrDefault(name, List.of()))));
    return new Entry(
        SETTINGS,
        Optional.of(group.name()),
        Optional.of(group.component()),
        Optional.empty(),
        members,
        List.of(),
        pattern(SETTINGS, group.name(), members),
        Origin.PATTERN);
  }

  /// What a declaration says about a member or a field, apart from its help for authors.
  private record Declared(
      String name,
      String type,
      boolean optional,
      List<String> words,
      @Nullable LocalNames names,
      NameRule rule) {}

  /// Joins a declaration with its help.
  ///
  /// @param otherDescription stands in where the help has no description
  private static Member member(
      Declared declared,
      MemberPresentation facts,
      @Nullable String otherDescription,
      List<Field> fields) {
    MemberHelp.ValueHelp help =
        MemberHelp.memberHelp(declared.name(), facts, declared.type(), declared.names());
    String write = (help.syntax() + " " + help.guidance().orElse("")).strip();
    var notes = new ArrayList<String>();
    condition(facts).ifPresent(notes::add);
    target(declared.rule()).ifPresent(notes::add);
    facts
        .text("coordinate")
        .ifPresent(axis -> notes.add("It is a " + axis + " coordinate of the world."));
    return new Member(
        declared.name(),
        declared.type(),
        declared.optional() ? Presence.OPTIONAL : Presence.REQUIRED,
        write,
        unwritten(facts),
        facts.text("description").or(() -> Optional.ofNullable(otherDescription)),
        choices(declared.words(), facts),
        notes,
        fields.stream().map(field -> field(field, facts.field(field.name()))).toList());
  }

  /// A field of a record has no fields of its own.
  private static Member field(Field field, MemberPresentation facts) {
    return member(
        new Declared(
            field.name(),
            field.type(),
            field.optional(),
            field.choices(),
            field.names().orElse(null),
            field.rule()),
        facts,
        null,
        List.of());
  }

  /// How to write the value is left out, so that no reader writes one.
  private static Member solvedMember(Member member) {
    return new Member(
        member.name(),
        member.type(),
        Presence.SOLVED,
        "A solver fills this in. Leave it out of the design.",
        Optional.empty(),
        member.description(),
        List.of(),
        List.of(),
        List.of());
  }

  /// A default that the declaration names wins over the one in its help.
  private static Member withDefault(Member member, String value) {
    return new Member(
        member.name(),
        member.type(),
        member.presence(),
        member.write(),
        Optional.of("`" + value + "`"),
        member.description(),
        member.choices(),
        member.notes(),
        member.fields());
  }

  /// What holds when the design leaves the member out, as far as its help says so.
  private static Optional<String> unwritten(MemberPresentation facts) {
    String value = MemberHelp.bound(facts, "default");
    return value.isEmpty()
        ? facts.text("inherits").map(setting -> "the setting `" + setting + "`")
        : Optional.of("`" + value + "`");
  }

  /// The label stands in where a word has no description.
  private static List<Choice> choices(List<String> words, MemberPresentation facts) {
    Map<String, JsonObject> rows = MemberHelp.choiceFacts(facts);
    return words.stream()
        .map(word ->
            new Choice(
                word,
                MemberHelp.text(rows.get(word), "description")
                    .or(() -> MemberHelp.text(rows.get(word), "label"))
                    .orElse("")))
        .toList();
  }

  /// Names every word, since a reader of the guide has no completion to see the rest.
  private static Optional<String> condition(MemberPresentation facts) {
    if (!(facts.facts().members().get("appliesWhen") instanceof JsonObject condition)
        || !(condition.members().get("words") instanceof JsonArray values)) {
      return Optional.empty();
    }
    String words =
        values.elements().stream()
            .filter(JsonString.class::isInstance)
            .map(word -> "`" + ((JsonString) word).value() + "`")
            .collect(Collectors.joining(" or "));
    return MemberHelp.text(condition, "member")
        .map(name -> "It applies when `" + name + "` is " + words + ".");
  }

  /// Which elements the name may refer to. An aspect says more than the kinds that have it today.
  private static Optional<String> target(NameRule rule) {
    if (!rule.aspects().isEmpty()) {
      return Optional.of(
          "The element it names needs "
              + rule.aspects().stream()
                  .map(aspect -> "`" + EditorResult.Aspects.label(aspect) + "`")
                  .collect(Collectors.joining(" or "))
              + ".");
    }
    return rule.kinds()
        .filter(kinds -> !kinds.isEmpty())
        .map(kinds ->
            "It names an element of kind "
                + kinds.stream().map(kind -> "`" + kind + "`").collect(Collectors.joining(" or "))
                + ".");
  }

  /// Says where the second spelling of a list entry may stand.
  private static String nested(NestedBlock block) {
    String word = block.word().text();
    String parents =
        block.parents().keySet().stream()
            .map(parent -> "`" + parent.text() + "`")
            .sorted()
            .collect(Collectors.joining(" or "));
    String inside =
        block.root() && !parents.isEmpty()
            ? "directly in the element or in " + parents
            : block.root() ? "directly in the element" : "in " + parents;
    return "An entry of `"
        + block.member().text()
        + "` can also be written as a block `"
        + word
        + " <name> { ... }` "
        + inside
        + ".";
  }

  private static String sentence(String text) {
    return Character.toUpperCase(text.charAt(0)) + text.substring(1);
  }

  /// The smallest block that has every required member, with placeholders for the values.
  private static String pattern(String word, String name, List<Member> members) {
    var text = new StringBuilder(word).append(' ').append(name).append(" {\n");
    for (Member member : members) {
      if (member.presence() != Presence.REQUIRED) continue;
      text.append("  ")
          .append(member.name())
          .append(" = ")
          .append(placeholder(member))
          .append('\n');
    }
    return text.append('}').toString();
  }

  /// A number is never 0 here, because most sizes have to be positive.
  private static String placeholder(Member member) {
    if (!member.choices().isEmpty()) return member.choices().getFirst().word();
    return switch (member.type()) {
      case "INTEGER", "NUMBER" -> "1";
      default -> Explainer.exampleValue(member.type());
    };
  }

  private static String quoted(String value) {
    return "\"" + value + "\"";
  }
}
