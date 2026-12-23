package org.assemblyengine.engine.plan.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.world.physics.Physics;

/// What the block pack families declare that the plan reads, each by block id. A family that
/// declares nothing of a kind has no entry of it, so the planner asks whether a block is listed
/// rather than what an empty declaration says.
///
/// @param payloads the `default_payload` of each family that declares one
/// @param connections the connection rules of each family that declares any, by block id and then
///   by the property each predicts
/// @param physics the `physics` of each family that declares one, which the gravity and leaf rules
///   read
/// @param posts the `post` of each family that declares one, which the post rule predicts
/// @param raisers the block of each family that declares `raises_post`
/// @param merges the `merge` of each family that declares one, which makes the overlays of several
///   elements in one cell merge
/// @param masks the `mask` of each family that names a property, a payload tag or a transition,
///   which decides when a cell is in place; a block with no entry has the empty mask
/// @param designSets the `design_set` of each family that declares one, the payload tag paths a
///   design sets, which an extension element's part replaces in the family's default payload
/// @param corners the `corner` of each family that declares one, which the corner rule predicts
public record FamilyDeclarations(
    Map<String, String> payloads,
    Map<String, SortedMap<String, Connection>> connections,
    Map<String, Physics> physics,
    Map<String, Post> posts,
    Set<String> raisers,
    Map<String, List<String>> merges,
    Map<String, Mask> masks,
    Map<String, List<List<String>>> designSets,
    Map<String, Corner> corners) {
  private static final List<String> SIDES = List.of("north", "south", "west", "east");
  private static final String SHAPE = "shape";

  /// No family declares anything.
  public static final FamilyDeclarations NONE =
      new FamilyDeclarations(Map.of(), Map.of(), Map.of(), Map.of(), Set.of(), Map.of(), Map.of());

  /// Copies the maps and the set.
  public FamilyDeclarations {
    payloads = Map.copyOf(payloads);
    connections = Map.copyOf(connections);
    physics = Map.copyOf(physics);
    posts = Map.copyOf(posts);
    raisers = Set.copyOf(raisers);
    merges = Map.copyOf(merges);
    masks = Map.copyOf(masks);
    designSets = Map.copyOf(designSets);
    corners = Map.copyOf(corners);
  }

  /// Whether a block that a design uses has a property that follows its neighbors, that no family
  /// describes and that the design does not give, so that the plan would have to guess it. The
  /// properties that follow neighbors are the four sides, when the block has all four, and `shape`.
  ///
  /// @param block the block the design uses
  /// @param listed what the registry dump lists for it
  /// @param given the properties the design writes
  public boolean leavesUndescribed(String block, Registry.Family listed, Set<String> given) {
    Set<String> properties = listed.states().properties().keySet();
    var following = new ArrayList<String>();
    if (properties.containsAll(SIDES)) {
      following.addAll(SIDES);
    }
    if (properties.contains(SHAPE)) {
      following.add(SHAPE);
    }

    return following.stream()
        .anyMatch(property -> !given.contains(property) && !describes(block, property));
  }

  /// Whether a block has a `shape` that no family describes, so that nothing tells which way it
  /// turns a block beside it.
  ///
  /// @param block the block
  /// @param listed what the registry dump lists for it
  public boolean leavesShapeUndescribed(String block, Registry.Family listed) {
    return listed.states().properties().containsKey(SHAPE) && !describes(block, SHAPE);
  }

  /// Whether a family has a connection rule for a property, predicts it as its corner or lists it
  /// under `merge`.
  private boolean describes(String block, String property) {
    Corner corner = corners.get(block);
    return (corner != null && corner.property().equals(property))
        || (connections.containsKey(block) && connections.get(block).containsKey(property))
        || merges.getOrDefault(block, List.of()).contains(property);
  }

  /// The declarations of families that declare no `corner`.
  public FamilyDeclarations(
      Map<String, String> payloads,
      Map<String, SortedMap<String, Connection>> connections,
      Map<String, Physics> physics,
      Map<String, Post> posts,
      Set<String> raisers,
      Map<String, List<String>> merges,
      Map<String, Mask> masks,
      Map<String, List<List<String>>> designSets) {
    this(payloads, connections, physics, posts, raisers, merges, masks, designSets, Map.of());
  }

  /// The declarations of families that declare no `design_set` and no `corner`.
  public FamilyDeclarations(
      Map<String, String> payloads,
      Map<String, SortedMap<String, Connection>> connections,
      Map<String, Physics> physics,
      Map<String, Post> posts,
      Set<String> raisers,
      Map<String, List<String>> merges,
      Map<String, Mask> masks) {
    this(payloads, connections, physics, posts, raisers, merges, masks, Map.of());
  }
}
