package org.assemblyengine.engine.language;

import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.language.syntax.Syntax.Block;
import org.assemblyengine.engine.language.syntax.Syntax.RecordValue;
import org.assemblyengine.extension.api.space.Box;

/// Checks retained site geometry against the effective source bytes of the binding.
public final class CapturedConstraints {
  private CapturedConstraints() {}

  /// Requires exactly the captured site bounds and named protection boxes.
  public static boolean match(
      Map<String, EditorResult.Source> sources, EditorResult.SiteConstraints constraints) {
    var protections = new TreeMap<String, EditorResult.Box>(CodePointOrder.INSTANCE);
    Optional<EditorResult.Box> bounds = Optional.empty();
    for (var entry : sources.entrySet()) {
      if (!(SourceReader.read(entry.getKey(), entry.getValue().bytes())
          instanceof Outcome.Done<Parsed> done)) return false;
      for (var item : done.value().tree().items()) {
        if (!(item instanceof Block block)) continue;
        if (entry.getKey().equals("site.ae") && block.type().text().equals("site")) {
          if (bounds.isPresent()) return false;
          bounds = box(block, "bounds");
          if (bounds.isEmpty()) return false;
        } else if (block.type().text().equals("protection")) {
          Optional<EditorResult.Box> box = box(block, "box");
          if (box.isEmpty()
              || protections.putIfAbsent(block.name().text(), box.orElseThrow()) != null)
            return false;
        }
      }
    }
    return bounds.isPresent()
        && constraints.bounds().equals(bounds.orElseThrow())
        && constraints.protections().equals(protections);
  }

  /// Reads the checked box shape in a block member.
  private static Optional<EditorResult.Box> box(Block block, String member) {
    return Shapes.only(block.body(), member)
        .filter(value -> value.value() instanceof RecordValue)
        .flatMap(value -> Shapes.box((RecordValue) value.value()))
        .map(CapturedConstraints::box);
  }

  private static EditorResult.Box box(Box box) {
    return new EditorResult.Box(
        box.min().x(), box.min().y(), box.min().z(), box.max().x(), box.max().y(), box.max().z());
  }
}
