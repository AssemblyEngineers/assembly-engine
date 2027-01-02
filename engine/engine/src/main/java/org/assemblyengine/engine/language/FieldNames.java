package org.assemblyengine.engine.language;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.EditorResult.NameRule;
import org.assemblyengine.engine.kit.Kit;

/// The names visible in one assembly. Both binding and recovery feed this lookup local spellings,
/// after resolving the component and stripping the selected assembly's qualifier.
public final class FieldNames {
  private final Map<String, String> elements = new LinkedHashMap<>();
  private final Set<String> ambiguous = new LinkedHashSet<>();
  private final Map<String, Set<String>> definitions = new LinkedHashMap<>();

  /// Record the resolved kind, withholding any spelling declared more than once.
  public void element(String name, String kind) {
    if (elements.putIfAbsent(name, kind) != null) ambiguous.add(name);
  }

  /// A duplicate or unresolved declaration cannot establish a missing name or a wrong kind.
  void uncertain(String name) {
    ambiguous.add(name);
  }

  boolean ambiguous(String name) {
    return ambiguous.contains(name);
  }

  /// Add a definition, retaining the first occurrence in each scope.
  public void define(String scope, String word) {
    definitions.computeIfAbsent(scope, _ -> new LinkedHashSet<>()).add(word);
  }

  /// All definitions in this scope, in encounter order.
  public List<String> open(String scope) {
    return List.copyOf(definitions.getOrDefault(scope, Set.of()));
  }

  /// Only names from successfully read, effective kits can extend an open scope.
  public static Map<String, List<String>> kitNames(Collection<Kit> kits) {
    var names = fromKits(kits);
    var result = new LinkedHashMap<String, List<String>>();
    names.definitions.forEach((scope, words) -> result.put(scope, List.copyOf(words)));
    return result;
  }

  /// Each kit category contributes only to its own scope.
  private static FieldNames fromKits(Collection<Kit> kits) {
    var names = new FieldNames();
    for (Kit kit : kits) {
      kit.roles().forEach(role -> names.define("role", role.name()));
      kit.braces().forEach(brace -> names.define("brace", brace.name()));
      kit.sections().forEach(section -> names.define("section", section.name()));
      kit.parts().forEach(part -> names.define("part", part.name()));
    }
    return names;
  }

  /// A written open name waits for the kits. Its position is the original word, including when the
  /// enclosing record came from a nested block.
  public record Open(String scope, String word, Place place) {}

  /// Only requests still unmatched by the design need a kit lookup.
  List<Open> unmatched(List<Open> requests) {
    return requests.stream()
        .filter(request ->
            !definitions.getOrDefault(request.scope(), Set.of()).contains(request.word()))
        .toList();
  }

  /// A remaining unmatched request is a warning at the original word.
  public static List<Finding> warnings(List<Open> requests, Collection<Kit> kits) {
    if (requests.isEmpty()) return List.of();
    var kitWords = fromKits(kits);
    var warnings = new ArrayList<Finding>();
    for (Open request : kitWords.unmatched(requests)) {
      warnings.add(
          new Finding.Named(Code.OPEN_NAME, Cause.UNDEFINED_NAME, request.place(), request.word()));
    }
    return warnings;
  }

  /// The design kind of a known element, or an empty string for an unknown name.
  public String kind(String name) {
    return elements.getOrDefault(name, "");
  }

  /// Inference changes the order alone. An explicit list restricts both validity and display.
  public List<String> targets(NameRule rule, String owner, String field) {
    List<String> accepted = rule.kinds().orElse(List.of());
    String first = accepted.isEmpty() ? preferred(owner, field) : "";
    var ahead = new ArrayList<String>();
    var rest = new ArrayList<String>();
    elements.forEach((name, kind) -> {
      if (ambiguous.contains(name) || !accepts(accepted, kind)) return;
      (kind.equals(first) ? ahead : rest).add(name);
    });
    ahead.addAll(rest);
    return ahead;
  }

  private static boolean accepts(List<String> kinds, String kind) {
    return kinds.isEmpty() || kinds.contains(kind);
  }

  /// Check the entire local spelling against the declared requirement.
  public Optional<Cause> refusal(NameRule rule, String name) {
    if (rule.kinds().isEmpty() || ambiguous.contains(name)) return Optional.empty();
    if (!elements.containsKey(name)) return Optional.of(Cause.UNKNOWN_ELEMENT);
    return accepts(rule.kinds().orElseThrow(), elements.get(name))
        ? Optional.empty()
        : Optional.of(Cause.WRONG_KIND);
  }

  /// Try the field as written before inflecting it.
  private String preferred(String owner, String field) {
    var kinds = new LinkedHashSet<>(elements.values());
    var exact = preferred(kinds, owner, field);
    if (!exact.isEmpty()) return exact;
    return singular(field).map(word -> preferred(kinds, owner, word)).orElse("");
  }

  /// A suffix can suggest a kind only when it identifies one.
  private static String preferred(Set<String> kinds, String owner, String field) {
    if (kinds.contains(field)) return field;
    String suffix = "_" + field;
    if (kinds.contains(owner + suffix)) return owner + suffix;
    var matches = kinds.stream().filter(kind -> kind.endsWith(suffix)).limit(2).toList();
    return matches.size() == 1 ? matches.getFirst() : "";
  }

  /// Inflect only the final word and require a usable stem before changing it.
  static Optional<String> singular(String field) {
    int start = field.lastIndexOf('_') + 1;
    String word = field.substring(start);
    String stem;
    if (word.endsWith("ies")) {
      stem = word.substring(0, word.length() - 3);
      if (stem.length() < 2) return Optional.empty();
      stem += "y";
    } else if (word.matches(".*(?:s|x|z|ch|sh)es")) {
      stem = word.substring(0, word.length() - 2);
    } else if (word.endsWith("s") && !word.matches(".*[sui]s")) {
      stem = word.substring(0, word.length() - 1);
    } else {
      return Optional.empty();
    }
    return stem.length() < 2 ? Optional.empty() : Optional.of(field.substring(0, start) + stem);
  }

  /// Describe one row, preferring the author's singular to an inferred word.
  public static String row(String field, EditorResult.MemberPresentation facts) {
    return facts
        .text("singular")
        .or(() -> singular(field))
        .map(word -> {
          String article = "aeiouAEIOU".indexOf(word.charAt(0)) >= 0 ? "an " : "a ";
          return article + word.replace('_', ' ');
        })
        .orElse("a row of `" + field + "`");
  }
}
