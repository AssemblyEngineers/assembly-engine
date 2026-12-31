package org.assemblyengine.engine.solve;

import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.EditorResult.SolvedBinding;
import org.assemblyengine.engine.layout.ElementScope;
import org.assemblyengine.extension.api.Name;

/// The continuing part of a current input requirement. Keep the reference even when it names
/// nothing, and the name even when two publishers have identical digests.
public final class CurrentInputs {
  private CurrentInputs() {}

  /// The resolved names retain list order and repetitions.
  public record Requirement(String reference, String member, List<String> names) {
    /// Keeps the captured order independent of later changes to the caller's list.
    public Requirement {
      names = List.copyOf(names);
    }
  }

  /// Resolves the same explicit values and defaults as lowering, in declaration order.
  public static List<Requirement> requirements(SolvedBinding binding, String target) {
    return requirements(binding.metadata(), binding.elements(), target);
  }

  /// Resolves requirements before a job starts, using the editor's lowered elements.
  public static List<Requirement> requirements(
      EditorResult.Metadata metadata, List<EditorResult.Element> elements, String target) {
    var element = element(elements, target);
    var kind = kind(metadata, element);
    var result = new ArrayList<Requirement>();
    for (var read : kind.reads()) {
      if (read.read() != EditorResult.ReadKind.DIGEST || read.target().isEmpty()) continue;
      var names =
          kind.named(element, read.member()).map(CurrentInputs::names).orElse(List.of()).stream()
              .map(name -> ElementScope.reference(target, name))
              .toList();
      for (String name : names) {
        var declared = kind(metadata, element(elements, name)).solved().orElseThrow();
        if (!declared.contains(read.target())) {
          throw new IllegalArgumentException(name + " does not declare solved " + read.target());
        }
      }
      result.add(new Requirement(read.member(), read.target(), names));
    }
    return List.copyOf(result);
  }

  private static List<String> names(JsonValue value) {
    if (value instanceof JsonString name) return List.of(name.value());
    return ((JsonArray) value).elements().stream().map(CurrentInputs::text).toList();
  }

  /// Kernel names cannot supply solved data.
  private static EditorResult.Element element(List<EditorResult.Element> elements, String name) {
    return elements.stream()
        .filter(item -> item.name().equals(name) && !item.component().equals("kernel"))
        .findFirst()
        .orElseThrow(() -> new IllegalArgumentException(name + " is no extension element"));
  }

  /// A kind name alone cannot identify a declaration across components.
  private static EditorResult.Kind kind(
      EditorResult.Metadata metadata, EditorResult.Element element) {
    return metadata.kinds().stream()
        .filter(k -> k.component().equals(element.component()) && k.name().equals(element.kind()))
        .findFirst()
        .orElseThrow(() -> new IllegalArgumentException("missing kind for " + element.name()));
  }

  /// Records the exact named digests offered to the solver. The caller checks freshness separately.
  public static Optional<JsonArray> answers(SolvedBinding binding, String target) {
    var rows = new ArrayList<JsonValue>();
    for (var requirement : requirements(binding, target)) {
      var names = new ArrayList<JsonValue>();
      for (String name : requirement.names()) {
        var digest = HexFormat.of().formatHex(binding.namedDigests().apply(name));
        names.add(new JsonArray(List.of(new JsonString(name), new JsonString("sha256:" + digest))));
      }
      rows.add(
          new JsonArray(
              List.of(
                  new JsonString(requirement.reference()),
                  new JsonString(requirement.member()),
                  new JsonArray(names))));
    }
    return rows.isEmpty() ? Optional.empty() : Optional.of(new JsonArray(rows));
  }

  /// Checks the wire shape independently of the registration that will replay it.
  public static JsonArray read(JsonArray rows) {
    var seen = new LinkedHashSet<String>();
    if (rows.elements().isEmpty()) throw new IllegalArgumentException("empty current inputs");
    for (var row : rows.elements()) {
      var fields = exact(row, 3);
      if (!seen.add(new Name(text(fields.getFirst())).text())) {
        throw new IllegalArgumentException("repeated current input");
      }
      new Name(text(fields.get(1)));
      for (var entry : ((JsonArray) fields.getLast()).elements()) {
        var pair = exact(entry, 2);
        new Name(text(pair.getFirst()));
        new Fingerprint(text(pair.getLast()));
      }
    }
    return rows;
  }

  private static List<JsonValue> exact(JsonValue value, int size) {
    var values = ((JsonArray) value).elements();
    if (values.size() != size) throw new IllegalArgumentException("invalid current input");
    return values;
  }

  private static String text(JsonValue value) {
    return ((JsonString) value).value();
  }
}
