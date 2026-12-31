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
import org.assemblyengine.engine.layout.ElementScope;
import org.assemblyengine.extension.api.space.Box;
import org.jspecify.annotations.Nullable;

/// Checks retained site geometry against the effective source bytes of the binding.
public final class CapturedConstraints {
  private CapturedConstraints() {}

  /// A survey names the site's dimension even when the selected snapshot is absent or wrong.
  public static String dimension(Map<String, EditorResult.Source> sources) {
    if (sources.containsKey("world.ae")) return assembly(sources).dimension();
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
    throw new IllegalArgumentException("missing captured assembly dimension");
  }

  /// Read the sole assembly header from retained bytes, including its visible directory identity.
  private static Headers.Assembly assembly(Map<String, EditorResult.Source> sources) {
    Headers.world("world.ae", java.util.Objects.requireNonNull(sources.get("world.ae")).bytes());
    var paths =
        sources.keySet().stream().filter(path -> path.matches("[^/]+/assembly[.]ae")).toList();
    if (paths.size() != 1) throw new IllegalArgumentException("Expected one captured assembly.");
    String path = paths.getFirst();
    var header =
        Headers.assembly(path, java.util.Objects.requireNonNull(sources.get(path)).bytes());
    if (!path.equals(ElementScope.of(header.name()).assembly() + "/assembly.ae")) {
      throw new IllegalArgumentException("Captured assembly does not match its directory.");
    }
    return header;
  }

  /// The checkpoint may carry incomplete or malformed headers.
  private static Optional<Headers.Assembly> checkedAssembly(
      Map<String, EditorResult.Source> sources) {
    try {
      return Optional.of(assembly(sources));
    } catch (IllegalArgumentException _) {
      return Optional.empty();
    }
  }

  /// Requires exactly the captured bounds, named protection boxes and allowed names.
  public static boolean match(
      Map<String, EditorResult.Source> sources, EditorResult.SiteConstraints constraints) {
    var protections = new TreeMap<String, EditorResult.Box>(CodePointOrder.INSTANCE);
    var allows = new TreeMap<String, Set<String>>(CodePointOrder.INSTANCE);
    Optional<EditorResult.Box> bounds = Optional.empty();
    ElementScope scope = null;
    if (sources.containsKey("world.ae")) {
      var captured = checkedAssembly(sources);
      if (captured.isEmpty()) return false;
      var header = captured.orElseThrow();
      scope = ElementScope.of(header.name());
      bounds = Optional.of(box(header.bounds()));
    }
    for (var entry : sources.entrySet()) {
      var read =
          scope == null
              ? SourceReader.read(entry.getKey(), entry.getValue().bytes())
              : SourceReader.readDesign(entry.getKey(), entry.getValue().bytes());
      if (!(read instanceof Outcome.Done<Parsed> done)) return false;
      for (var item : done.value().tree().items()) {
        if (!(item instanceof Block block)) continue;
        if (entry.getKey().equals("site.ae") && block.type().text().equals("site")) {
          if (bounds.isPresent()) return false;
          bounds = box(block, "bounds");
          if (bounds.isEmpty()) return false;
        } else if (block.type().text().equals("protection")
            && !protection(done.value(), block, protections, allows, scope)) {
          return false;
        }
      }
    }
    return bounds.filter(constraints.bounds()::equals).isPresent()
        && sameProtections(constraints, protections, allows);
  }

  /// A protection with no allows member is distinct from one with an explicit empty list.
  private static boolean sameProtections(
      EditorResult.SiteConstraints constraints,
      Map<String, EditorResult.Box> protections,
      Map<String, Set<String>> allows) {
    return constraints.protections().equals(protections) && constraints.allows().equals(allows);
  }

  /// Adds a protection's box and what it allows, and says whether both have a checked shape and no
  /// protection before it has its name.
  private static boolean protection(
      Parsed parsed,
      Block block,
      Map<String, EditorResult.Box> protections,
      Map<String, Set<String>> allows,
      @Nullable ElementScope scope) {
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

    var local = localNames(names, scope);
    if (local.isEmpty()) return false;
    allows.put(name, local.orElseThrow());
    return true;
  }

  /// A foreign qualifier makes the retained protection inconsistent with this assembly.
  private static Optional<Set<String>> localNames(
      List<String> names, @Nullable ElementScope scope) {
    try {
      return Optional.of(
          Set.copyOf(scope == null ? names : names.stream().map(scope::local).toList()));
    } catch (IllegalArgumentException _) {
      return Optional.empty();
    }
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
