package org.assemblyengine.engine.language.explain;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.command.Guide;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.language.explain.GuideKinds.Choice;
import org.assemblyengine.engine.language.explain.GuideKinds.Entry;
import org.assemblyengine.engine.language.explain.GuideKinds.Member;
import org.assemblyengine.engine.language.explain.GuideKinds.Origin;
import org.assemblyengine.engine.language.explain.GuideKinds.Presence;

/// Writes the guide for a person or a coding agent who starts without any knowledge of designs.
public final class GuideText {
  private static final String ANY_ASSEMBLY = "<assembly>";

  private GuideText() {}

  /// Whether the world can use an extension that it names.
  public enum Installation {
    /// Its kinds are in the guide.
    INSTALLED,
    /// The world names it and its lock does not hold it.
    MISSING
  }

  /// An extension that the world names.
  ///
  /// @param release its version, or nothing when its archive states none
  public record Component(String id, Optional<String> release, Installation installation) {}

  /// The open world.
  ///
  /// @param assembly the folder of the designs
  /// @param components the extensions that the world names, in its order
  /// @param metadata the declarations of every installed extension
  public record World(String assembly, List<Component> components, EditorResult.Metadata metadata) {
    /// Copies the extensions.
    public World {
      components = List.copyOf(components);
    }
  }

  /// Answers a request in a folder that belongs to no world.
  public static Outcome<Guide> withoutWorld(Guide.Query query) {
    return answer(
        new Scope(ANY_ASSEMBLY, List.of(), GuideKinds.builtIn(), GuidePage.newWorld()), query);
  }

  /// Answers a request in a world. Extensions that the world does not name are left out.
  public static Outcome<Guide> of(World world, Guide.Query query) {
    var entries = new ArrayList<Entry>(GuideKinds.builtIn());
    var used = new TreeSet<String>();
    world.components().forEach(component -> used.add(component.id()));
    entries.addAll(GuideKinds.declared(world.metadata(), used));
    return answer(new Scope(world.assembly(), world.components(), entries, ""), query);
  }

  /// What the guide describes.
  ///
  /// @param advice what to do first, or nothing when a world is open
  private record Scope(
      String assembly, List<Component> components, List<Entry> entries, String advice) {}

  /// An unknown name refuses the whole request, since a partial answer would hide it.
  private static Outcome<Guide> answer(Scope scope, Guide.Query query) {
    if (query.kinds().isEmpty()) return new Outcome.Done<>(whole(scope, query));

    var chosen = new ArrayList<Entry>();
    var unknown = new ArrayList<Finding>();
    for (String name : query.kinds().stream().distinct().toList()) {
      var named = scope.entries().stream().filter(entry -> entry.word().equals(name)).toList();
      if (named.isEmpty()) {
        unknown.add(new Finding.Named(Code.UNKNOWN_KIND, Cause.UNKNOWN, Place.NONE, name));
      }
      chosen.addAll(named);
    }
    if (!unknown.isEmpty()) return new Outcome.Refused<>(unknown);
    var text = new StringBuilder(versions(scope, query));
    chosen.forEach(entry -> text.append('\n').append(full(entry)));
    var facts = facts(scope, query);
    facts.put("kinds", rows(chosen, GuideText::row));
    return new Outcome.Done<>(new Guide(new JsonObject(facts), text.toString()));
  }

  /// The language, the order of work and every kind.
  private static Guide whole(Scope scope, Guide.Query query) {
    String page =
        GuidePage.language(scope.assembly())
            + "\n"
            + GuidePage.work(scope.assembly())
            + (scope.advice().isEmpty() ? "" : "\n" + scope.advice());
    var facts = facts(scope, query);
    facts.put("page", new JsonString(page));
    String kinds =
        switch (query.detail()) {
          case LISTED -> {
            facts.put("kinds", rows(scope.entries(), GuideText::heading));
            yield overview(scope.entries());
          }
          case FULL -> {
            facts.put("kinds", rows(scope.entries(), GuideText::row));
            yield scope.entries().stream().map(GuideText::full).collect(Collectors.joining("\n"));
          }
        };
    return new Guide(new JsonObject(facts), versions(scope, query) + "\n" + page + "\n" + kinds);
  }

  /// The line that tells a reader with an older copy that it is older.
  private static String versions(Scope scope, Guide.Query query) {
    String components =
        scope.components().stream().map(GuideText::component).collect(Collectors.joining(", "));
    return "Guide of ae "
        + query.version()
        + (components.isEmpty() ? "" : " with " + components)
        + ".\n";
  }

  /// An extension that is missing has no kinds below, so the line says why.
  private static String component(Component component) {
    return component.id()
        + " "
        + switch (component.installation()) {
          case INSTALLED -> component.release().orElse("(version unknown)");
          case MISSING -> "(not installed)";
        };
  }

  /// One line for each kind, with the members it needs where the author wrote no summary.
  private static String overview(List<Entry> entries) {
    var text = new StringBuilder("# Kinds\n\nEvery world has these:\n\n");
    Optional<String> last = Optional.empty();
    for (Entry entry : entries) {
      if (!entry.component().equals(last)) {
        last = entry.component();
        text.append("\nFrom the extension `").append(last.orElseThrow()).append("`:\n\n");
      }
      text.append("- `").append(entry.title()).append("`").append(purpose(entry)).append('\n');
    }
    return text.append("\n`ae guide <kind>` shows a kind in full.\n").toString();
  }

  /// The required members stand in for a kind whose author wrote no summary.
  private static String purpose(Entry entry) {
    if (entry.summary().isPresent()) {
      return ": " + firstSentence(entry.summary().orElseThrow());
    }
    String needed =
        entry.members().stream()
            .filter(member -> member.presence() == Presence.REQUIRED)
            .map(member -> "`" + member.name() + "`")
            .collect(Collectors.joining(", "));
    return needed.isEmpty() ? "" : " needs " + needed;
  }

  private static String firstSentence(String text) {
    int end = text.indexOf(". ");
    return end < 0 ? text : text.substring(0, end + 1);
  }

  /// Leaves nothing out, since a reader asks for one kind when about to write it.
  private static String full(Entry entry) {
    var text = new StringBuilder("# ").append(entry.title());
    entry.component().ifPresent(id -> text.append(" (from ").append(id).append(")"));
    text.append("\n\n");
    entry.summary().ifPresent(summary -> text.append(summary).append("\n\n"));
    for (Member member : entry.members()) append(text, member, "");
    entry.notes().forEach(note -> text.append('\n').append(note).append('\n'));
    text.append('\n')
        .append(
            entry.origin() == Origin.DECLARED
                ? "Example:"
                : "The required members. The values are a pattern and not a recommendation:");
    return text.append("\n\n```\n").append(entry.example()).append("\n```\n").toString();
  }

  /// Writes a member, then the fields of its records one step further in.
  private static void append(StringBuilder text, Member member, String indent) {
    var sentences = new ArrayList<String>();
    member.description().ifPresent(sentences::add);
    boolean described =
        member.choices().stream().anyMatch(choice -> !choice.description().isEmpty());
    if (member.choices().isEmpty()) {
      if (!member.write().isEmpty()) sentences.add(member.write());
    } else {
      sentences.add(described ? "Write one of the words below." : words(member.choices()));
    }
    member.unwritten().ifPresent(value -> sentences.add("Without it: " + value + "."));
    sentences.addAll(member.notes());
    text.append(indent)
        .append("- `")
        .append(member.name())
        .append(member.presence() == Presence.REQUIRED ? "` (required)" : "`")
        .append(": ")
        .append(String.join(" ", sentences))
        .append('\n');
    if (described) {
      for (Choice choice : member.choices()) {
        text.append(indent).append("  - `").append(choice.word()).append('`');
        if (!choice.description().isEmpty()) text.append(": ").append(choice.description());
        text.append('\n');
      }
    }
    for (Member field : member.fields()) append(text, field, indent + "  ");
  }

  /// The words a member accepts, each with its meaning where the author gave one.
  private static String words(List<Choice> choices) {
    return "Write one of "
        + choices.stream()
            .map(choice -> "`" + choice.word() + "`")
            .collect(Collectors.joining(", "))
        + ".";
  }

  /// The members that every answer starts with.
  private static Map<String, JsonValue> facts(Scope scope, Guide.Query query) {
    var members = new LinkedHashMap<String, JsonValue>();
    members.put("ae", new JsonString(query.version()));
    members.put("components", rows(scope.components(), GuideText::componentRow));
    return members;
  }

  /// A missing release is left out, as the text says that it is unknown.
  private static JsonObject componentRow(Component component) {
    var members = new LinkedHashMap<String, JsonValue>();
    members.put("id", new JsonString(component.id()));
    component.release().ifPresent(release -> members.put("release", new JsonString(release)));
    members.put("state", word(component.installation()));
    return new JsonObject(members);
  }

  private static JsonObject heading(Entry entry) {
    return new JsonObject(headingMembers(entry));
  }

  /// What the short and the full row of a kind share.
  private static Map<String, JsonValue> headingMembers(Entry entry) {
    var members = new LinkedHashMap<String, JsonValue>();
    members.put("kind", new JsonString(entry.word()));
    entry.group().ifPresent(group -> members.put("group", new JsonString(group)));
    entry.component().ifPresent(id -> members.put("component", new JsonString(id)));
    entry.summary().ifPresent(summary -> members.put("summary", new JsonString(summary)));
    return members;
  }

  /// The facts of the full text, so that a program needs no second request.
  private static JsonObject row(Entry entry) {
    var members = headingMembers(entry);
    members.put("members", rows(entry.members(), GuideText::memberRow));
    members.put("notes", rows(entry.notes(), JsonString::new));
    members.put("example", new JsonString(entry.example()));
    members.put("example_origin", word(entry.origin()));
    return new JsonObject(members);
  }

  /// Facts that the author didn't give are left out.
  private static JsonObject memberRow(Member member) {
    var members = new LinkedHashMap<String, JsonValue>();
    members.put("name", new JsonString(member.name()));
    members.put("type", new JsonString(member.type()));
    members.put("presence", word(member.presence()));
    member.description().ifPresent(text -> members.put("description", new JsonString(text)));
    if (!member.write().isEmpty()) members.put("write", new JsonString(member.write()));
    member.unwritten().ifPresent(value -> members.put("unwritten", new JsonString(value)));
    if (!member.choices().isEmpty()) {
      members.put("choices", rows(member.choices(), GuideText::choiceRow));
    }
    if (!member.notes().isEmpty()) members.put("notes", rows(member.notes(), JsonString::new));
    if (!member.fields().isEmpty()) {
      members.put("fields", rows(member.fields(), GuideText::memberRow));
    }
    return new JsonObject(members);
  }

  /// A word without a meaning keeps its row, so every accepted word is listed.
  private static JsonObject choiceRow(Choice choice) {
    var members = new LinkedHashMap<String, JsonValue>();
    members.put("word", new JsonString(choice.word()));
    if (!choice.description().isEmpty()) {
      members.put("description", new JsonString(choice.description()));
    }
    return new JsonObject(members);
  }

  private static JsonString word(Enum<?> value) {
    return new JsonString(value.name().toLowerCase(Locale.ROOT));
  }

  private static <T> JsonArray rows(List<T> values, Function<T, ? extends JsonValue> row) {
    Stream<JsonValue> rows = values.stream().map(row);
    return new JsonArray(rows.toList());
  }
}
