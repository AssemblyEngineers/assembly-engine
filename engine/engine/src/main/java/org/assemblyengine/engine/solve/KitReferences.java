package org.assemblyengine.engine.solve;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CanonicalStream;
import org.assemblyengine.canonical.json.CanonicalStream.NotCanonical;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.language.Formatter;
import org.assemblyengine.engine.language.LibraryPath;
import org.assemblyengine.engine.schema.Forms;

/// The target's effective kit references. File digests cover bytes, so only a solver that asks for
/// the reference depends on which file supplied those bytes.
public final class KitReferences {
  private final Map<String, JsonValue> answers = new TreeMap<>(CodePointOrder.INSTANCE);

  /// Starts with no questions for this solve.
  public KitReferences() {}

  /// Records one question, including an absent optional member.
  public Optional<String> ask(EditorResult.Kind kind, EditorResult.Element target, String member) {
    var answer = kind.named(target, member).orElse(JsonNull.NULL);
    answers.put(member, answer);
    return answer instanceof JsonString reference
        ? Optional.of(reference.value())
        : Optional.empty();
  }

  /// An unasked question takes no space in a solved context.
  public Optional<JsonArray> observation() {
    if (answers.isEmpty()) return Optional.empty();
    return Optional.of(
        new JsonArray(
            answers.entrySet().stream()
                .<JsonValue>map(entry ->
                    new JsonArray(List.of(new JsonString(entry.getKey()), entry.getValue())))
                .toList()));
  }

  /// Checks the ordered evidence independently of the current site's library locks.
  public static KitReferences read(CanonicalStream input) throws NotCanonical {
    SolveInputs.require(input, CanonicalStream.Token.START_ARRAY);
    var saved = new KitReferences();
    String previous = "";
    for (var row : LinkDeclaration.array(input.value())) {
      var fields = LinkDeclaration.exact(row, 2);
      String member = LinkDeclaration.word(fields.getFirst());
      if (CodePointOrder.INSTANCE.compare(previous, member) >= 0) throw SolveInputs.invalid();
      var answer = fields.getLast();
      if (answer != JsonNull.NULL && !valid(LinkDeclaration.text(answer)))
        throw SolveInputs.invalid();
      saved.answers.put(member, answer);
      previous = member;
    }
    if (saved.answers.isEmpty()) throw SolveInputs.invalid();
    return saved;
  }

  /// Both namespaces take the same kit suffix. Component stores are private to solvers.
  private static boolean valid(String reference) {
    if (!Formatter.isKit(reference)) return false;
    if (LibraryPath.meant(reference)) {
      return LibraryPath.read(reference).filter(path -> !path.reserved()).isPresent();
    }
    return Forms.DATA_PATH.matcher(reference).matches() && !reference.startsWith("stores/");
  }

  /// A lost declaration is stale even if a replacement member happens to have the same text.
  public boolean matches(EditorResult.Kind kind, EditorResult.Element target) {
    return answers.entrySet().stream()
        .allMatch(entry ->
            kind.kits().contains(entry.getKey())
                && kind.named(target, entry.getKey())
                    .orElse(JsonNull.NULL)
                    .equals(entry.getValue()));
  }
}
