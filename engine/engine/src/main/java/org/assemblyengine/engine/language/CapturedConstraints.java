package org.assemblyengine.engine.language;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.language.syntax.Syntax.Block;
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
    Headers.capturedWorld(
        "world.ae", java.util.Objects.requireNonNull(sources.get("world.ae")).bytes());
    var paths =
        sources.keySet().stream().filter(path -> path.matches("[^/]+/assembly[.]ae")).toList();
    if (paths.size() != 1) throw new IllegalArgumentException("Expected one captured assembly.");
    String path = paths.getFirst();
    return Headers.assemblyInDirectory(
        path, java.util.Objects.requireNonNull(sources.get(path)).bytes());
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
    var designs = new ArrayList<Parsed>();
    Optional<EditorResult.Box> bounds = Optional.empty();
    ElementScope scope = null;
    if (sources.containsKey("world.ae")) {
      var captured = checkedAssembly(sources);
      if (captured.isEmpty()) return false;
      var header = captured.orElseThrow();
      scope = ElementScope.of(header.name());
      bounds = Optional.of(box(header.bounds()));
    }
    for (String path : sources.keySet().stream().sorted(CodePointOrder.INSTANCE).toList()) {
      if (scope != null
          && (path.equals("world.ae") || path.equals(scope.assembly() + "/assembly.ae"))) {
        continue;
      }
      byte[] bytes = Objects.requireNonNull(sources.get(path)).bytes();
      var read =
          scope == null ? SourceReader.read(path, bytes) : SourceReader.readDesign(path, bytes);
      if (!(read instanceof Outcome.Done<Parsed> done)) return false;
      if (!path.equals("site.ae")) {
        designs.add(done.value());
        continue;
      }
      if (bounds.isPresent()) return false;
      bounds = siteBounds(done.value());
      if (bounds.isEmpty()) return false;
    }
    if (bounds.filter(constraints.bounds()::equals).isEmpty()) return false;
    return matchesProtections(designs, scope, constraints);
  }

  /// Compare the checked protections from the expanded design with the retained values.
  private static boolean matchesProtections(
      List<Parsed> designs,
      @Nullable ElementScope scope,
      EditorResult.SiteConstraints constraints) {
    var protections = new TreeMap<String, EditorResult.Box>(CodePointOrder.INSTANCE);
    var allows = new TreeMap<String, Set<String>>(CodePointOrder.INSTANCE);
    var captured = Binder.capturedProtections(designs, scope);
    if (captured.isEmpty()) return false;
    for (var protection : captured.orElseThrow()) {
      String name = protection.block().name().text();
      Box box = Sites.protection(name, protection.members(), allows);
      if (protections.putIfAbsent(name, box(box)) != null) return false;
    }
    return sameProtections(constraints, protections, allows);
  }

  /// A legacy site file supplies one set of bounds and cannot contain design protections.
  private static Optional<EditorResult.Box> siteBounds(Parsed site) {
    Optional<EditorResult.Box> bounds = Optional.empty();
    for (var block : site.blocks()) {
      if (block.type().text().equals(BuiltIn.PROTECTION.type())) return Optional.empty();
      if (!block.type().text().equals("site")) continue;
      if (bounds.isPresent()) return Optional.empty();
      bounds = box(block, "bounds");
      if (bounds.isEmpty()) return Optional.empty();
    }
    return bounds;
  }

  /// A protection with no allows member is distinct from one with an explicit empty list.
  private static boolean sameProtections(
      EditorResult.SiteConstraints constraints,
      Map<String, EditorResult.Box> protections,
      Map<String, Set<String>> allows) {
    return constraints.protections().equals(protections) && constraints.allows().equals(allows);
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
