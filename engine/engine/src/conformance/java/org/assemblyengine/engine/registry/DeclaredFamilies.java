package org.assemblyengine.engine.registry;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.plan.core.Connection;
import org.assemblyengine.engine.plan.core.Corner;
import org.assemblyengine.engine.plan.core.FamilyDeclarations;
import org.assemblyengine.engine.plan.core.Post;
import org.assemblyengine.engine.schema.Tree;
import org.assemblyengine.world.physics.Physics;

/// The declarations a fixture's `families.json` makes about how blocks follow their neighbors, read
/// as a block pack's file is, for a case with no jar.
public final class DeclaredFamilies {
  private DeclaredFamilies() {}

  /// The connection rules, physics, posts, corners and merges of the file, with nothing else it
  /// declares.
  public static FamilyDeclarations read(Path file) throws IOException {
    var value =
        assertInstanceOf(
            ReadResult.Accepted.class, CanonicalJson.readValue(Files.readAllBytes(file)));
    var connections = new LinkedHashMap<String, SortedMap<String, Connection>>();
    var physics = new LinkedHashMap<String, Physics>();
    var posts = new LinkedHashMap<String, Post>();
    var raisers = new LinkedHashSet<String>();
    var corners = new LinkedHashMap<String, Corner>();
    var merges = new LinkedHashMap<String, List<String>>();
    BlockPacks.families(Tree.of(value.value(), Cause.INVALID_MEMBERS, file.toString()))
        .forEach((block, declaration) -> {
          connections.put(block, declaration.behavior().connections());
          declaration.behavior().physics().ifPresent(role -> physics.put(block, role));
          declaration.behavior().post().ifPresent(post -> posts.put(block, post));
          if (declaration.behavior().raisesPost()) raisers.add(block);
          declaration.behavior().corner().ifPresent(corner -> corners.put(block, corner));
          declaration.merge().ifPresent(merge -> merges.put(block, merge));
        });
    return new FamilyDeclarations(
        Map.of(), connections, physics, posts, raisers, merges, Map.of(), Map.of(), corners);
  }
}
