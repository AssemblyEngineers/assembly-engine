package org.assemblyengine.engine.index;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.layout.ElementScope;
import org.assemblyengine.engine.layout.WorldFormat;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.schema.Tree;
import org.jspecify.annotations.Nullable;

/// A manifest and each acceptance can independently belong to the imported part of the history.
record IndexScope(@Nullable WorldView layout, boolean imported) {
  static final IndexScope SITE = new IndexScope(null, false);

  boolean shared() {
    return layout != null && layout.features().contains(WorldFormat.SHARED_CLAIMS);
  }

  /// Only local evidence can omit the world identity.
  Tree check(Tree root, List<String> members) {
    return check(root, members, List.of());
  }

  /// Earlier acceptances retain the shape in effect when they were written.
  Tree check(Tree root, List<String> members, List<String> optional) {
    var world = layout;
    if (world == null || imported) return root.object(members, List.of());
    var required = new ArrayList<>(members);
    required.addAll(List.of("format", "world"));
    root.object(required, optional);
    if (root.member("format").integer() != 2
        || !world.world().equals(root.member("world").string())) {
      throw root.mismatch("must identify this world in format 2");
    }
    return root;
  }

  /// Keep numerical IDs untouched. Exact local names are qualified only at the imported boundary.
  String element(String name, Tree node) {
    var world = layout;
    if (world == null) return name;
    try {
      if (!imported && shared()) {
        int dot = name.indexOf('.');
        if (dot < 0) throw node.mismatch("must be a full element name");
        return ElementScope.of(name.substring(0, dot)).requireFull(name);
      }
      if (!imported) return world.scope().requireFull(name);
      if (name.indexOf('.') >= 0) throw node.mismatch("must be a local element name");
      if (shared()) return world.origin().orElseThrow().scope().qualify(name);
      return world.scope().qualify(name);
    } catch (IllegalArgumentException e) {
      throw node.mismatch("invalid element identity in assembly " + world.assembly());
    }
  }

  /// The world identity participates in the manifest or acceptance fingerprint.
  static void identify(Map<String, JsonValue> members, @Nullable WorldView layout) {
    if (layout == null) return;
    members.put("world", new JsonString(layout.world()));
    members.put("format", new JsonInteger(2));
  }
}
