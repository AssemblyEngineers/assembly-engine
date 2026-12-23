package org.assemblyengine.authoring;

import java.math.BigInteger;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.command.ResourceLocation;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.RecordValue;
import org.jspecify.annotations.Nullable;

/// The settings a request gives a survey: an integer as a JSON integer, an exact number as its
/// reduced text, and a choice, a resource id or a name as its text.
public final class SurveySettings {
  private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9_]*");
  private static final Pattern REDUCED = Pattern.compile("(0|-?[1-9][0-9]*)(?:/([1-9][0-9]*))?");

  private SurveySettings() {}

  /// The first setting, in code point order of name, that a request gets wrong: one that the survey
  /// does not declare, a value of another type or outside the setting's limits, or a required
  /// setting that is left out.
  public static Optional<String> refused(OfferedSurvey survey, Map<String, JsonValue> given) {
    var declared = new TreeMap<String, Member>(CodePointOrder.INSTANCE);
    survey.declaration().settings().forEach(member -> declared.put(member.name().text(), member));
    var names = new TreeMap<String, @Nullable JsonValue>(CodePointOrder.INSTANCE);
    declared.keySet().forEach(name -> names.put(name, null));
    names.putAll(given);

    return names.entrySet().stream()
        .filter(entry -> !accepted(survey, declared.get(entry.getKey()), entry.getValue()))
        .map(Map.Entry::getKey)
        .findFirst();
  }

  /// The settings of a request that [#refused] passes, as the fields of a record. A setting that is
  /// left out reads as absent, or as its default through the `OrDefault` reads.
  public static RecordValue record(OfferedSurvey survey, Map<String, JsonValue> given) {
    var members = survey.declaration().settings().toArray(Member[]::new);
    var facts = new LinkedHashMap<String, JsonObject>();
    survey
        .presentation()
        .members()
        .forEach((name, presentation) -> facts.put(name, presentation.facts()));
    return new WorkerRecord(
        Member.records(new Name("settings"), members), new JsonObject(given), facts);
  }

  /// Whether a name and what a request gives it, either of which may be missing, are a setting and
  /// its value.
  private static boolean accepted(
      OfferedSurvey survey, @Nullable Member member, @Nullable JsonValue value) {
    if (member == null) return false;
    if (value == null) return member.presence() == Member.Presence.OPTIONAL;
    var presented = survey.presentation().members().get(member.name().text());
    var facts = presented == null ? new JsonObject(Map.of()) : presented.facts();
    return switch (member.type()) {
      case INTEGER -> value instanceof JsonInteger(long integer) && within(facts, integer);
      case NUMBER -> value instanceof JsonString(String text) && within(member, facts, text);
      case CHOICE -> value instanceof JsonString(String word) && member.choices().contains(word);
      case RESOURCE_ID -> value instanceof JsonString(String id) && ResourceLocation.isValid(id);
      case NAME -> value instanceof JsonString(String name) && NAME.matcher(name).matches();
      case BOX, ELEMENT, ELEMENTS, DATA_FILE, POSITIONS, RECORDS, INTEGERS ->
          throw new IllegalStateException("no survey declares a " + member.type() + " setting");
    };
  }

  private static boolean within(JsonObject facts, long value) {
    return !(facts.members().get("minimum") instanceof JsonInteger(long low) && value < low)
        && !(facts.members().get("maximum") instanceof JsonInteger(long high) && value > high);
  }

  /// Whether a text is a number's one reduced spelling and the number is inside the bounds.
  private static boolean within(Member member, JsonObject facts, String text) {
    Matcher number = REDUCED.matcher(text);
    if (!number.matches()) return false;
    var numerator = new BigInteger(number.group(1));
    var written = Optional.ofNullable(number.group(2));
    var denominator = written.map(BigInteger::new).orElse(BigInteger.ONE);
    // A whole number is written without its denominator, and a fraction in lowest terms.
    if ((written.isPresent() && denominator.equals(BigInteger.ONE))
        || !numerator.gcd(denominator).equals(BigInteger.ONE)
        || numerator.bitLength() >= Long.SIZE
        || denominator.bitLength() >= Long.SIZE) return false;

    var value = new Rational(numerator.longValueExact(), denominator.longValueExact());
    var low = facts.members().get("minimum");
    var high = facts.members().get("maximum");
    return (low == null || compare(value, Values.number(member, low)) >= 0)
        && (high == null || compare(value, Values.number(member, high)) <= 0);
  }

  /// Orders two exact numbers without overflowing their long parts.
  private static int compare(Rational left, Rational right) {
    return BigInteger.valueOf(left.numerator())
        .multiply(BigInteger.valueOf(right.denominator()))
        .compareTo(
            BigInteger.valueOf(right.numerator()).multiply(BigInteger.valueOf(left.denominator())));
  }
}
