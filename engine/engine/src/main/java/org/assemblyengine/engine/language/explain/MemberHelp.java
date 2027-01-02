package org.assemblyengine.engine.language.explain;

import java.math.BigInteger;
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
import org.assemblyengine.engine.editor.EditorResult.Kind;
import org.assemblyengine.engine.editor.EditorResult.LocalNames;
import org.assemblyengine.engine.editor.EditorResult.MemberPresentation;
import org.assemblyengine.engine.editor.EditorResult.Presentation;
import org.assemblyengine.engine.language.FieldNames;
import org.assemblyengine.engine.language.syntax.Numbers;
import org.jspecify.annotations.Nullable;

/// Formats captured presentation for the hover's plain author-text field.
final class MemberHelp {
  private static final int MEMBER_LIMIT = 8;
  private static final int CHOICE_LIMIT = 6;
  private static final BigInteger INT_MIN = BigInteger.valueOf(Integer.MIN_VALUE);
  private static final BigInteger INT_MAX = BigInteger.valueOf(Integer.MAX_VALUE);

  /// Syntax can be used in the hover summary. Guidance may contain authored units and belongs in
  /// the plain-text presentation, including when it can describe the syntax on its own.
  record ValueHelp(String syntax, Optional<String> guidance) {}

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
    if (members.size() > MEMBER_LIMIT) {
      text.add(members.size() + " members in all. Use completion to see what you can add.");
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
      ValueHelp help = memberHelp(name, facts, type, kind.names().get(name));
      if (!help.syntax().isEmpty()) text.add(help.syntax());
      help.guidance().ifPresent(text::add);
    } else {
      text.add("Write one of these words without quotes.").add(choices(facts, words));
    }
    applicability(facts).ifPresent(text::add);
    return text.toString();
  }

  static Optional<String> legacyDescription(Kind kind, String name) {
    return kind.docs().flatMap(docs -> Optional.ofNullable(docs.members().get(name)));
  }

  static boolean hasChoiceHelp(MemberPresentation facts) {
    return facts.facts().members().containsKey("socket")
        || facts.facts().members().get("choices") instanceof JsonArray rows
        && !rows.elements().isEmpty();
  }

  /// Keeps the description in its own paragraph, followed by facts that help write the value.
  static Optional<String> detail(MemberPresentation facts, List<String> words, ValueHelp help) {
    var text = new StringJoiner("\n\n");
    facts.text("description").ifPresent(text::add);
    if (hasChoiceHelp(facts)) text.add(choices(facts, words));
    help.guidance().ifPresent(text::add);
    applicability(facts).ifPresent(text::add);
    return text.length() == 0 ? Optional.empty() : Optional.of(text.toString());
  }

  /// Presentation rows can be in a different order from the declared words.
  static Map<String, JsonObject> choiceFacts(MemberPresentation facts) {
    var rows = facts.facts().members().get("choices");
    return indexed(rows instanceof JsonArray array ? array.elements() : List.of(), "word");
  }

  /// The declared words are the syntax. A label, even when supplied, never replaces a word.
  private static String choices(MemberPresentation facts, List<String> words) {
    var help = choiceFacts(facts);
    var socket = org.assemblyengine.engine.editor.SocketFacts.from(facts.facts());
    if (socket.isPresent() && words.isEmpty()) return socket.orElseThrow().alternatives();
    var text = new StringJoiner("\n");
    for (String word : words.subList(0, Math.min(words.size(), CHOICE_LIMIT))) {
      JsonObject row = help.get(word);
      text.add(
          "• "
              + word
              + socket.map(source -> " from " + source.providers().get(new org.assemblyengine.extension.api.Name(word))).orElse("")
              + text(row, "label").map(label -> " (" + label + ")").orElse("")
              + text(row, "description").map(description -> ": " + description).orElse(""));
    }
    if (words.size() > CHOICE_LIMIT)
      text.add("Use completion to see all " + words.size() + " choices.");
    return text.toString();
  }

  /// Completion and hover use the same declared or inferred name for one record.
  static ValueHelp memberHelp(
      String name, MemberPresentation facts, String type, @Nullable LocalNames names) {
    if (!type.equals("RECORDS")) return valueHelp(facts, type, names);
    String row = FieldNames.row(name, facts);
    return new ValueHelp(syntax(type, names), Optional.of("Write " + row + " for each entry."));
  }

  /// Presentation bounds guide how to write a value. They do not establish what a kind can build.
  static ValueHelp valueHelp(MemberPresentation facts, String type, @Nullable LocalNames names) {
    String minimum = bound(facts, "minimum");
    String maximum = bound(facts, "maximum");
    String unit = facts.text("unit").orElse("");
    boolean storageFloor = storageEdge(minimum, maximum, Integer.MIN_VALUE, Long.MIN_VALUE);
    boolean storageCeiling = storageEdge(maximum, minimum, Integer.MAX_VALUE, Long.MAX_VALUE);
    if (storageFloor) minimum = "";
    if (storageCeiling) maximum = "";
    if ((storageFloor || storageCeiling) && maximum.isEmpty() && describesMinimum(type, minimum)) {
      return new ValueHelp("", Optional.of(ordinaryNumber(type, minimum, unit)));
    }
    String scope = type.equals("INTEGERS") ? " per entry" : "";
    return new ValueHelp(syntax(type, names), limits(minimum, maximum, unit, scope));
  }

  /// Integral ratios are captured as integer spellings. A narrow endpoint is still meaningful if
  /// the opposite bound falls outside that storage range, or if both bounds name the same value.
  private static boolean storageEdge(String bound, String opposite, int narrow, long wide) {
    if (bound.equals(opposite)) return false;
    return bound.equals(Long.toString(wide))
        || (bound.equals(Integer.toString(narrow))
            && (opposite.isEmpty() || fitsIntRange(opposite)));
  }

  /// A fraction can cross a storage endpoint even when its rounded value fits.
  private static boolean fitsIntRange(String bound) {
    return Numbers.reduced(bound)
        .map(value ->
            value.numerator().compareTo(INT_MIN.multiply(value.denominator())) >= 0
                && value.numerator().compareTo(INT_MAX.multiply(value.denominator())) <= 0)
        .orElse(false);
  }

  /// A positive whole number starts at one, but a positive exact number can be smaller than one.
  private static boolean describesMinimum(String type, String minimum) {
    return minimum.isEmpty()
        || minimum.equals("0")
        || (!type.equals("NUMBER") && minimum.equals("1"));
  }

  /// Keeps units in the same instruction when the remaining bound can be spelled in words.
  private static String ordinaryNumber(String type, String minimum, String unit) {
    boolean list = type.equals("INTEGERS");
    String units = units(unit, list ? " per entry" : "");
    if (type.equals("NUMBER")) {
      return minimum.equals("0")
          ? "Write a nonnegative number" + units + " as an integer, decimal or fraction."
          : "Write an integer, decimal or fraction" + units + ".";
    }
    String sign =
        switch (minimum) {
          case "0" -> "nonnegative ";
          case "1" -> "positive ";
          default -> "";
        };
    String spelling =
        list
            ? "Write a list of " + sign + "whole numbers in brackets"
            : "Write a " + sign + "whole number";
    String negative = sign.isEmpty() ? ", with a minus sign for negative values" : "";
    return spelling + units + negative + ".";
  }

  /// A supplied unit still applies when there is no explicit lower or upper limit to display.
  private static Optional<String> limits(
      String minimum, String maximum, String unit, String scope) {
    String suffix = units(unit, "") + ".";
    if (!minimum.isEmpty() && !maximum.isEmpty()) {
      return Optional.of("Limits" + scope + ": " + minimum + " to " + maximum + suffix);
    }
    if (!minimum.isEmpty()) {
      return Optional.of("Lower limit" + scope + ": " + minimum + suffix);
    }
    if (!maximum.isEmpty()) {
      return Optional.of("Upper limit" + scope + ": " + maximum + suffix);
    }
    return unit.isEmpty() ? Optional.empty() : Optional.of("Unit" + scope + ": " + unit + ".");
  }

  private static String units(String unit, String scope) {
    return unit.isEmpty() ? "" : " (" + unit + scope + ")";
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
  private static String bound(MemberPresentation facts, String key) {
    return facts.facts().members().get(key) instanceof JsonInteger(long value)
        ? Long.toString(value)
        : facts.text(key).orElse("");
  }

  /// Retains the captured order so the same index can serve as the group's display order.
  private static Map<String, JsonObject> indexed(List<JsonValue> rows, String key) {
    var byKey = new LinkedHashMap<String, JsonObject>();
    for (JsonValue value : rows) {
      if (value instanceof JsonObject row) text(row, key).ifPresent(id -> byKey.put(id, row));
    }
    return byKey;
  }

  static Optional<String> text(@Nullable JsonObject row, String key) {
    return row != null && row.members().get(key) instanceof JsonString value
        ? Optional.of(value.value())
        : Optional.empty();
  }

  /// Describes the spelling only. Numeric and geometry examples could violate the kind's rules.
  private static String syntax(String type, @Nullable LocalNames names) {
    return switch (type) {
      case "BOX" ->
          "Write { min = [x, y, z] max = [x, y, z] } or { at = [x, y, z] size = [dx, dy, dz] } with"
              + " positive sizes.";
      case "INTEGER" -> "Write an integer.";
      case "WORLD_FORMAT" -> "Write 2.";
      case "COMPONENT_IDS" -> "Write a list of component ids in quotes, in brackets.";
      case "NUMBER" -> "Write an integer, decimal or fraction.";
      case "RESOURCE_ID" -> "Write the resource id in quotes.";
      case "ELEMENT" -> "Write an element name without quotes.";
      case "NAME" -> "Write " + Explainer.nameText(names) + " without quotes.";
      case "ELEMENTS" -> "Write a list of element names without quotes, in brackets.";
      case "DATA_FILE" -> "Write the path under data/ in quotes.";
      case "POSITIONS" -> "Write a list of [x, y, z] positions in brackets.";
      case "INTEGERS" -> "Write a list of integers in brackets.";
      case "CHOICE" -> "Write a word without quotes.";
      case "PROPERTIES" -> "Write { name = value } with a word or whole number for each value.";
      case "RECORDS" -> "Write a list of records in brackets, each enclosed in braces.";
      default -> "Write a value of type " + type + ".";
    };
  }
}
