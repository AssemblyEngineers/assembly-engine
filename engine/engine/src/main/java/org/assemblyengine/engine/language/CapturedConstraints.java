package org.assemblyengine.engine.language;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.language.syntax.Syntax.Block;
import org.assemblyengine.engine.language.syntax.Syntax.Member;
import org.assemblyengine.engine.language.syntax.Syntax.RecordValue;
import org.assemblyengine.extension.api.space.Box;

/// Checks retained site geometry against the effective source bytes of the binding.
public final class CapturedConstraints {
  private CapturedConstraints() {}

  /// A survey names the site's dimension even when the selected snapshot is absent or wrong.
  public static String dimension(Map<String, EditorResult.Source> sources) {
    var source = sources.get("site.ae");
    if (source != null
        && SourceReader.read("site.ae", source.bytes())
            instanceof Outcome.Done<Parsed>(var parsed)) {
      for (var item : parsed.tree().items()) {
        if (item instanceof Block block && block.type().text().equals("site")) {
          var member = Shapes.only(block.body(), Language.DIMENSION).orElseThrow();
          if (MemberChecks.resourceId(parsed.source(), member)
              instanceof
              Outcome.Done<Site.MemberValue>(Site.MemberValue.ResourceIdValue(var name))) {
            return name;
          }
        }
      }
    }
    throw new IllegalArgumentException("missing captured site dimension");
  }

  /// Requires exactly the captured site bounds, named protection boxes and allowed names.
  public static boolean match(
      Map<String, EditorResult.Source> sources, EditorResult.SiteConstraints constraints) {
    var protections = new TreeMap<String, EditorResult.Box>(CodePointOrder.INSTANCE);
    var allows = new TreeMap<String, Set<String>>(CodePointOrder.INSTANCE);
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
        } else if (block.type().text().equals("protection")
            && !protection(done.value(), block, protections, allows)) {
          return false;
        }
      }
    }
    return bounds.isPresent()
        && constraints.bounds().equals(bounds.orElseThrow())
        && constraints.protections().equals(protections)
        && constraints.allows().equals(allows);
  }

  /// Adds a protection's box and what it allows, and says whether both have a checked shape and no
  /// protection before it has its name.
  private static boolean protection(
      Parsed parsed,
      Block block,
      Map<String, EditorResult.Box> protections,
      Map<String, Set<String>> allows) {
    String name = block.name().text();
    Optional<EditorResult.Box> box = box(block, "box");
    if (box.isEmpty() || protections.putIfAbsent(name, box.orElseThrow()) != null) return false;

    List<Member> members =
        Shapes.members(block.body()).stream()
            .filter(member -> member.name().text().equals(Language.ALLOWS))
            .toList();
    if (members.isEmpty()) return true;
    if (members.size() > 1
        || !(MemberChecks.elements(parsed.source(), members.getFirst())
            instanceof Outcome.Done<Site.MemberValue>(Site.MemberValue value))
        || !(value instanceof Site.MemberValue.ElementsValue(List<String> names))) return false;

    allows.put(name, Set.copyOf(names));
    return true;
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
