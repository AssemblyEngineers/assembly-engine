package org.assemblyengine.engine.plan.element;

import java.math.BigInteger;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.canonical.json.CanonicalStream;
import org.assemblyengine.canonical.json.CanonicalStream.NotCanonical;
import org.assemblyengine.canonical.json.CanonicalStream.Token;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.language.syntax.Numbers;
import org.assemblyengine.engine.solve.SavedChoice;

/// Evidence of optional scalar fallback lookups. The base context still accounts for written
/// settings and declarations in both versions of the context.
record SettingDefaults(Map<Key, Candidate> candidates, Optional<Map<Key, JsonValue>> observed) {
  private static final int ROW_LENGTH = 3;

  /// Component identity is necessary even when two groups use the same name.
  record Key(String component, String setting) implements Comparable<Key> {
    @Override
    public int compareTo(Key other) {
      int order = CodePointOrder.INSTANCE.compare(component, other.component);
      return order != 0 ? order : CodePointOrder.INSTANCE.compare(setting, other.setting);
    }
  }

  /// Which view can resolve a candidate to a specific registration.
  enum Access {
    SOLVER,
    ELEMENT_ONLY
  }

  /// An unwritten optional scalar whose declaration may supply a fallback.
  record Candidate(String type, JsonValue choices, Access access) {
    /// Validates a fallback against the scalar type used by the callback.
    private boolean accepts(JsonValue value) {
      if (value == JsonNull.NULL) return true;
      return switch (type) {
        case "INTEGER" -> value instanceof JsonInteger;
        case "NUMBER" -> value instanceof JsonString(String spelling) && canonicalNumber(spelling);
        case "CHOICE" -> choices instanceof JsonObject
            ? SavedChoice.validWord(value) : ((JsonArray) choices).elements().contains(value);
        default -> false;
      };
    }
  }

  /// Reads strictly ordered, unique lookups against the retained declarations before world replay.
  static Map<Key, JsonValue> read(CanonicalStream input, Map<Key, Candidate> candidates)
      throws NotCanonical {
    if (input.next() != Token.START_ARRAY) throw SolvedData.invalid();
    var lookups = new LinkedHashMap<Key, JsonValue>();
    var previous = new Key("", "");
    for (Token token = input.next(); token != Token.END_ARRAY; token = input.next()) {
      if (token != Token.START_ARRAY) throw SolvedData.invalid();
      var row = ((JsonArray) input.value()).elements();
      if (row.size() != ROW_LENGTH) throw SolvedData.invalid();
      var key = new Key(((JsonString) row.get(0)).value(), ((JsonString) row.get(1)).value());
      var value = row.getLast();
      var candidate = candidates.get(key);
      if (previous.compareTo(key) >= 0 || candidate == null || !candidate.accepts(value)) {
        throw SolvedData.invalid();
      }
      lookups.put(key, value);
      previous = key;
    }
    return Map.copyOf(lookups);
  }

  /// Matches after the base context, so each lookup still has the same declaration and absence.
  /// Legacy files do not establish which omissions contributed a fallback or which components the
  /// old callback could reach through an element.
  boolean matches(EditorResult.Metadata metadata, Set<String> ownComponents) {
    if (observed.isEmpty()) return candidates.isEmpty();
    var lookups = observed.orElseThrow();
    if (lookups.isEmpty()) return true;
    var groups = new LinkedHashMap<String, EditorResult.Group>();
    metadata.groups().forEach(group -> groups.put(group.component(), group));
    return lookups.entrySet().stream()
        .allMatch(row -> {
          var key = row.getKey();
          var group = Objects.requireNonNull(groups.get(key.component()));
          var facts = group.presentation().member(key.setting()).facts().members();
          return readable(key, ownComponents)
              && row.getValue().equals(facts.getOrDefault("default", JsonNull.NULL));
        });
  }

  private boolean readable(Key key, Set<String> ownComponents) {
    return Objects.requireNonNull(candidates.get(key)).access() == Access.SOLVER
        || ownComponents.contains(key.component());
  }

  /// Only the captured scalar spelling represents a number, even when other spellings are equal.
  private static boolean canonicalNumber(String spelling) {
    var reduced = Numbers.reduced(spelling).orElseThrow(SolvedData::invalid);
    if (!reduced.fits() || reduced.denominator().signum() <= 0) return false;
    var canonical =
        reduced.denominator().equals(BigInteger.ONE)
            ? reduced.numerator().toString()
            : reduced.numerator() + "/" + reduced.denominator();
    return spelling.equals(canonical);
  }
}
