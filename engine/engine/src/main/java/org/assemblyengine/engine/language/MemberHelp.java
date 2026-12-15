package org.assemblyengine.engine.language;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.StringJoiner;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.core.EditorResult.Kind;
import org.assemblyengine.engine.core.EditorResult.MemberPresentation;
import org.assemblyengine.engine.core.EditorResult.Presentation;
import org.jspecify.annotations.Nullable;

/// Formats captured presentation for the hover's plain author-text field.
final class MemberHelp {
  private static final int MEMBER_LIMIT = 8;
  private static final int CHOICE_LIMIT = 6;

  private MemberHelp() {}

  static boolean supplied(Kind kind) {
    return !kind.presentation().equals(Presentation.EMPTY) || kind.docs().isPresent();
  }

  /// Uses authored group order and declaration order within a group. Only writable names can
  /// appear, and a member without a matching display group goes at the end.
  static Optional<String> overview(Kind kind) {
    var groups = indexed(kind.presentation().groups(), "id");
    var grouped = new LinkedHashMap<String, List<Map.Entry<String, String>>>();
    groups.keySet().forEach(group -> grouped.put(group, new ArrayList<>()));
    List<Map.Entry<String, String>> ungrouped = new ArrayList<>();
    grouped.put("", ungrouped);
    Map<String, String> members = kind.editableMembers();
    members
        .entrySet()
        .forEach(member -> {
          String id = kind.presentation().member(member.getKey()).text("group").orElse("");
          grouped.getOrDefault(id, ungrouped).add(member);
        });

    var text = new StringJoiner("\n\n");
    int remaining = MEMBER_LIMIT;
    for (var group : grouped.entrySet()) {
      var declarations = group.getValue();
      if (declarations.isEmpty()) continue;
      if (remaining == 0) break;
      text.add(
          text(groups.get(group.getKey()), "label")
              .orElse(ungrouped.size() == members.size() ? "Members" : "Other members"));
      for (var declaration : declarations.subList(0, Math.min(declarations.size(), remaining))) {
        text.add(member(kind, declaration.getKey(), declaration.getValue()));
        remaining--;
      }
    }
    int omitted = members.size() - MEMBER_LIMIT;
    if (omitted > 0) {
      text.add("More members: " + omitted + ". Use completion to see their names.");
    }
    return text.length() == 0 ? Optional.empty() : Optional.of(text.toString());
  }

  /// Leads with the writable name so a display label cannot be mistaken for design syntax.
  private static String member(Kind kind, String name, String type) {
    MemberPresentation facts = kind.presentation().member(name);
    var text = new StringJoiner("\n");
    text.add(
        name
            + (kind.optional().contains(name) ? " (optional)" : " (required)")
            + facts.text("label").map(label -> " | " + label).orElse(""));
    facts.text("description").or(() -> legacyDescription(kind, name)).ifPresent(text::add);
    List<String> words = kind.choices().getOrDefault(name, List.of());
    if (words.isEmpty()) {
      text.add(syntax(type));
    } else {
      text.add("Write one of these words without quotes.").add(choices(facts, words));
    }
    numericGuidance(facts, type).ifPresent(text::add);
    applicability(facts).ifPresent(text::add);
    return text.toString();
  }

  static Optional<String> legacyDescription(Kind kind, String name) {
    return kind.docs().flatMap(docs -> Optional.ofNullable(docs.members().get(name)));
  }

  static boolean hasChoiceHelp(MemberPresentation facts) {
    return facts.facts().members().get("choices") instanceof JsonArray rows
        && !rows.elements().isEmpty();
  }

  /// Keeps the description in its own paragraph, followed by facts that help write the value.
  static Optional<String> detail(MemberPresentation facts, String type, List<String> words) {
    var text = new StringJoiner("\n\n");
    facts.text("description").ifPresent(text::add);
    if (hasChoiceHelp(facts) && !words.isEmpty()) text.add(choices(facts, words));
    numericGuidance(facts, type).ifPresent(text::add);
    applicability(facts).ifPresent(text::add);
    return text.length() == 0 ? Optional.empty() : Optional.of(text.toString());
  }

  /// The declared words are the syntax. A label, even when supplied, never replaces a word.
  private static String choices(MemberPresentation facts, List<String> words) {
    var rows = facts.facts().members().get("choices");
    var help = indexed(rows instanceof JsonArray array ? array.elements() : List.of(), "word");
    var text = new StringJoiner("\n");
    for (String word : words.subList(0, Math.min(words.size(), CHOICE_LIMIT))) {
      JsonObject row = help.get(word);
      text.add(
          "• "
              + word
              + text(row, "label").map(label -> " (" + label + ")").orElse("")
              + text(row, "description").map(description -> ": " + description).orElse(""));
    }
    int omitted = words.size() - CHOICE_LIMIT;
    if (omitted > 0) text.add("More choices: " + omitted + ". Use completion to see their words.");
    return text.toString();
  }

  /// The registered limits are suggestions, including when they describe each entry of a list.
  private static Optional<String> numericGuidance(MemberPresentation facts, String type) {
    Optional<String> minimum = bound(facts, "minimum");
    Optional<String> maximum = bound(facts, "maximum");
    Optional<String> unit = facts.text("unit");
    String scope = type.equals("INTEGERS") ? " per entry" : "";
    String units = unit.map(value -> " " + value).orElse("");
    if (minimum.isPresent() && maximum.isPresent()) {
      return Optional.of(
          "Suggested range" + scope + ": " + minimum.get() + " to " + maximum.get() + units + ".");
    }
    if (minimum.isPresent()) {
      return minimum.map(value -> "Suggested minimum" + scope + ": " + value + units + ".");
    }
    if (maximum.isPresent()) {
      return maximum.map(value -> "Suggested maximum" + scope + ": " + value + units + ".");
    }
    return unit.map(value -> "Unit: " + value + ".");
  }

  /// Uses the controller's design name and words. Long conditions are summarized without presenting
  /// a truncated list as the full condition.
  private static Optional<String> applicability(MemberPresentation facts) {
    if (facts.facts().members().get("appliesWhen") instanceof JsonObject condition
        && condition.members().get("words") instanceof JsonArray values) {
      if (values.elements().size() > CHOICE_LIMIT) {
        return text(condition, "member")
            .map(name -> "Applies to " + values.elements().size() + " choices for " + name + ".");
      }
      List<String> words =
          values.elements().stream()
              .filter(JsonString.class::isInstance)
              .map(JsonString.class::cast)
              .map(JsonString::value)
              .toList();
      if (!words.isEmpty()) {
        return text(condition, "member")
            .map(name -> "Applies when " + name + " is " + String.join(" or ", words) + ".");
      }
    }
    return Optional.empty();
  }

  /// A rational bound is already written in exact design syntax.
  private static Optional<String> bound(MemberPresentation facts, String key) {
    return facts.facts().members().get(key) instanceof JsonInteger(long value)
        ? Optional.of(Long.toString(value))
        : facts.text(key);
  }

  /// Retains the captured order so the same index can serve as the group's display order.
  private static Map<String, JsonObject> indexed(List<JsonValue> rows, String key) {
    var byKey = new LinkedHashMap<String, JsonObject>();
    for (JsonValue value : rows) {
      if (value instanceof JsonObject row) text(row, key).ifPresent(id -> byKey.put(id, row));
    }
    return byKey;
  }

  private static Optional<String> text(@Nullable JsonObject row, String key) {
    return row != null && row.members().get(key) instanceof JsonString value
        ? Optional.of(value.value())
        : Optional.empty();
  }

  /// Describes the spelling only. Numeric and geometry examples could violate the kind's rules.
  static String syntax(String type) {
    return switch (type) {
      case "BOX" -> "Write { min = [x, y, z] max = [x, y, z] }.";
      case "INTEGER" -> "Write an integer.";
      case "NUMBER" -> "Write an integer, decimal or fraction.";
      case "RESOURCE_ID" -> "Write the resource id in quotes.";
      case "ELEMENT" -> "Write an element name without quotes.";
      case "ELEMENTS" -> "Write a list of element names without quotes, in brackets.";
      case "DATA_FILE" -> "Write the path under data/ in quotes.";
      case "POSITIONS" -> "Write a list of [x, y, z] positions in brackets.";
      case "INTEGERS" -> "Write a list of integers in brackets.";
      case "CHOICE" -> "Write a word without quotes.";
      case "RECORDS" -> "Write a list of records in brackets, each enclosed in braces.";
      default -> "Write a value of type " + type + ".";
    };
  }
}
