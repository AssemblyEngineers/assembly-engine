package org.assemblyengine.engine.language;

import java.util.ArrayList;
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
import org.assemblyengine.engine.editor.EditorResult.Claim;
import org.assemblyengine.engine.editor.EditorResult.NameRule;
import org.assemblyengine.extension.api.Aspect;

/// The names visible in one assembly. Both binding and recovery feed this lookup local spellings,
/// after resolving the component and stripping the selected assembly's qualifier.
public final class FieldNames {
  private final Map<String, Claim> elements = new LinkedHashMap<>();
  private final Map<Claim, Set<Aspect.Id>> claims = new LinkedHashMap<>();
  private final Set<String> ambiguous = new LinkedHashSet<>();
  private final Map<String, Set<String>> definitions = new LinkedHashMap<>();

  /// A lookup for kit names alone needs no element declarations.
  public FieldNames() {}

  /// Index the checked claims once for every reference in the assembly.
  public FieldNames(Optional<EditorResult.Aspects> aspects) {
    aspects.ifPresent(facts ->
        facts
            .definitions()
            .forEach((label, claimants) -> {
              var id = EditorResult.Aspects.id(label);
              for (var claimant : claimants) {
                claims.computeIfAbsent(claimant, _ -> new LinkedHashSet<>()).add(id);
              }
            }));
  }

  /// Record the resolved component and kind, withholding any spelling declared more than once.
  public void element(String name, String component, String kind) {
    if (elements.putIfAbsent(name, new Claim(component, kind)) != null) ambiguous.add(name);
  }

  /// A duplicate or unresolved declaration cannot establish a missing name or a wrong kind.
  public void uncertain(String name) {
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

  /// A snapshot of the words in each scope for editor recovery.
  public Map<String, List<String>> definitions() {
    var result = new LinkedHashMap<String, List<String>>();
    definitions.forEach((scope, words) -> result.put(scope, List.copyOf(words)));
    return result;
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
  public List<Finding> warnings(List<Open> requests) {
    var warnings = new ArrayList<Finding>();
    for (Open request : unmatched(requests)) {
      warnings.add(
          new Finding.Named(Code.OPEN_NAME, Cause.UNDEFINED_NAME, request.place(), request.word()));
    }
    return warnings;
  }

  /// The design kind of a known element, or an empty string for an unknown name.
  public String kind(String name) {
    var target = elements.get(name);
    return target == null ? "" : target.kind();
  }

  /// Inference changes the order alone. An explicit kind list takes precedence over inference.
  public List<String> targets(NameRule rule, String owner, String field) {
    String first = rule.kinds().orElse(List.of()).isEmpty() ? preferred(owner, field) : "";
    var ahead = new ArrayList<String>();
    var rest = new ArrayList<String>();
    elements.forEach((name, target) -> {
      if (ambiguous.contains(name) || !accepts(rule, target)) return;
      (target.kind().equals(first) ? ahead : rest).add(name);
    });
    ahead.addAll(rest);
    return ahead;
  }

  /// Inference and kind lists use design words. Only a checked claim uses the full identity.
  private boolean accepts(NameRule rule, Claim target) {
    if (!rule.aspects().isEmpty()) {
      var offered = claims.getOrDefault(target, Set.of());
      return rule.aspects().stream().anyMatch(offered::contains);
    }
    var kinds = rule.kinds().orElse(List.of());
    return kinds.isEmpty() || kinds.contains(target.kind());
  }

  /// Check the entire local spelling against the declared requirement.
  public Optional<Cause> refusal(NameRule rule, String name) {
    if (!rule.requiresTarget() || ambiguous.contains(name)) return Optional.empty();
    if (!elements.containsKey(name)) return Optional.of(Cause.UNKNOWN_ELEMENT);
    return accepts(rule, elements.get(name)) ? Optional.empty() : Optional.of(Cause.WRONG_KIND);
  }

  /// Try the field as written before inflecting it.
  private String preferred(String owner, String field) {
    var kinds = new LinkedHashSet<String>();
    elements.values().forEach(target -> kinds.add(target.kind()));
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
