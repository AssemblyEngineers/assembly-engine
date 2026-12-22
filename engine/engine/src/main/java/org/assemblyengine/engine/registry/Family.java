package org.assemblyengine.engine.registry;

import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.SortedMap;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.plan.core.Connection;
import org.assemblyengine.engine.plan.core.Corner;
import org.assemblyengine.engine.plan.core.Post;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.world.physics.Physics;

/// A block family a block pack declares, as the groups of what it declares. A caller reads where
/// the family is declared and what it declared through [#origin] and [#declared]. The accessors
/// below read what a plan and an apply use straight through the groups of [#writes] and
/// [#behavior], so a caller reads `family.mask()` as it would a component of the record.
///
/// @param block the block id
/// @param origin the pack that declares it
/// @param declared its declaration as the pack wrote it
/// @param writes what a plan and an apply write for it
/// @param behavior how it reacts to the blocks around it and to gravity
public record Family(
    String block, Origin origin, Declared declared, Writes writes, Behavior behavior) {
  /// Where a family is declared.
  ///
  /// @param component the id of the block pack that declares it
  /// @param jar the path of the jar of the pack, relative to the site directory, where a finding
  ///   about the family is placed
  public record Origin(String component, String jar) {}

  /// A family's declaration as its pack wrote it.
  ///
  /// @param declaration the canonical JSON text of the value of the block id's member of the pack's
  ///   `families.json`
  /// @param fingerprint its declaration fingerprint, such as `sha256:` and 64 hexadecimal digits
  public record Declared(String declaration, String fingerprint) {}

  /// What a plan and an apply write for a family's block.
  ///
  /// @param defaultPayload its `default_payload`, when it has one
  /// @param mask its `mask`, which apply sends
  /// @param merge the properties of its `merge`, in the order it lists them, empty when it declares
  ///   none (a `merge` that lists none is refused)
  /// @param designSet the payload tag paths its `design_set` lists, in the order it lists them,
  ///   empty when it declares none (a `design_set` that lists none is refused)
  public record Writes(
      Optional<String> defaultPayload,
      Mask mask,
      List<String> merge,
      List<List<String>> designSet) {
    /// Copies the merge and the design set.
    public Writes {
      merge = List.copyOf(merge);
      designSet = designSet.stream().<List<String>>map(List::copyOf).toList();
    }
  }

  /// What a family says of how its block reacts to the blocks around it and to gravity.
  ///
  /// @param connections its connection rules, by the property each predicts, in code point order
  /// @param physics its `physics`, the block's role in the gravity and leaf rules, when it has one
  /// @param post its `post`, the property the post rule predicts, when it has one
  /// @param raisesPost whether it declares `raises_post`
  /// @param corner its `corner`, the property the corner rule predicts, when it has one
  public record Behavior(
      SortedMap<String, Connection> connections,
      Optional<Physics> physics,
      Optional<Post> post,
      boolean raisesPost,
      Optional<Corner> corner) {
    /// Copies the connections.
    public Behavior {
      var copy = new TreeMap<String, Connection>(CodePointOrder.INSTANCE);
      copy.putAll(connections);
      connections = Collections.unmodifiableSortedMap(copy);
    }

    /// The behavior of a family with no `corner`.
    public Behavior(
        SortedMap<String, Connection> connections,
        Optional<Physics> physics,
        Optional<Post> post,
        boolean raisesPost) {
      this(connections, physics, post, raisesPost, Optional.empty());
    }
  }

  /// The declaration fingerprint, such as `sha256:` and 64 hexadecimal digits.
  public String fingerprint() {
    return declared.fingerprint();
  }

  /// The `default_payload` of the family, when it has one.
  public Optional<String> defaultPayload() {
    return writes.defaultPayload();
  }

  /// The `mask` of the family, which apply sends.
  public Mask mask() {
    return writes.mask();
  }

  /// The properties of the `merge` of the family, in the order it lists them, empty when it
  /// declares none.
  public List<String> merge() {
    return writes.merge();
  }

  /// The payload tag paths of the `design_set` of the family, in the order it lists them, empty
  /// when it declares none.
  public List<List<String>> designSet() {
    return writes.designSet();
  }

  /// The connection rules of the family, by the property each predicts, in code point order.
  public SortedMap<String, Connection> connections() {
    return behavior.connections();
  }

  /// The `physics` of the family, the block's role in the gravity and leaf rules, when it has one.
  public Optional<Physics> physics() {
    return behavior.physics();
  }

  /// The `post` of the family, the property the post rule predicts, when it has one.
  public Optional<Post> post() {
    return behavior.post();
  }

  /// Whether the family declares `raises_post`.
  public boolean raisesPost() {
    return behavior.raisesPost();
  }

  /// The `corner` of the family, the property the corner rule predicts, when it has one.
  public Optional<Corner> corner() {
    return behavior.corner();
  }
}
