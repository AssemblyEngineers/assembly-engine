package org.assemblyengine.engine.plan.directory;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.assemblyengine.engine.layout.ElementScope;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.schema.Forms;
import org.assemblyengine.engine.schema.Tree;
import org.jspecify.annotations.Nullable;

/// The namespace selected before reading a plan determines its schema and name projection.
record PlanScope(
    @Nullable WorldView world,
    boolean imported,
    String assembly,
    String dimension,
    boolean shared) {
  static final PlanScope SITE = new PlanScope(null, false, "", "", false);

  /// A shared plan lives only in the current world namespace.
  static PlanScope sharedWorld(WorldView world) {
    return new PlanScope(world, false, world.assembly(), world.dimension(), true);
  }

  /// An imported manifest retains its old identity and original file hashes.
  List<String> fields(List<String> original) {
    if (world == null || imported) return original;
    var required = new ArrayList<>(original);
    required.addAll(List.of("format", "world", "assembly"));
    if (shared) required.add("features");
    return required;
  }

  /// Require exact identities for new plans and keep the assembly's dimension for both formats.
  void check(Tree manifest, String dimension) {
    var layout = world;
    if (layout == null) return;
    if (!this.dimension.equals(dimension)) {
      throw manifest.member("dimension").mismatch("must match the assembly dimension");
    }
    if (imported) return;
    if (shared
        && !layout
            .features()
            .equals(manifest.member("features").array().stream().map(Tree::string).toList())) {
      throw manifest.mismatch("must identify the exact world features");
    }
    if (manifest.member("format").integer() != 2
        || !layout.world().equals(manifest.member("world").string())
        || !assembly.equals(manifest.member("assembly").string())) {
      throw manifest.mismatch("must identify this world and assembly in format 2");
    }
  }

  /// Only cell evidence can refer to a different assembly. The row must prove each name.
  String contender(Tree node) {
    if (!shared) return element(node);
    var name = node.string();
    int dot = name.indexOf('.');
    if (dot < 1) throw node.mismatch("must be a full element name");
    return node.build(() -> ElementScope.of(name.substring(0, dot)).requireFull(name));
  }

  /// Validate local evidence before qualifying it. A new plan must already carry full names.
  String element(Tree node) {
    var layout = world;
    if (layout == null || imported) {
      String local = node.string(PlanCellLayout.ELEMENT_NAME, "must be an element name");
      return layout == null ? local : ElementScope.of(assembly).qualify(local);
    }
    try {
      return ElementScope.of(assembly).requireFull(node.string());
    } catch (IllegalArgumentException e) {
      throw node.mismatch("must be a full element name in assembly " + assembly);
    }
  }

  /// A local data path belongs to the selected assembly. A library path belongs to the world.
  Pattern dataFiles() {
    var layout = world;
    if (layout == null || imported) return PlanReader.DATA_FILE;
    return Pattern.compile(
        "(?:"
            + Pattern.quote(assembly)
            + "/|\\.ae-world/libraries/[0-9a-f]{64}/)data/"
            + Forms.DATA_PATH.pattern());
  }
}
