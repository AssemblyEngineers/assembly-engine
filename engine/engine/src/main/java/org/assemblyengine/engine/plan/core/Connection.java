package org.assemblyengine.engine.plan.core;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Registry;

/// A connection rule of a block pack family. It is in the shared plan package rather than the
/// registry package, which reads it, because the plan reader reaches the cell planner that uses it,
/// and checking reaches nothing of the registry package.
///
/// @param direction the neighbor the property follows
/// @param connected the property's value when the neighbor matches an entry of `neighbors`
/// @param unconnected the property's value when the neighbor matches none
/// @param neighbors at least one entry, none repeated
/// @param covered the property's value instead of `connected` when the block above covers the side,
///   which only a rule for a side has
public record Connection(
    Registry.Direction direction,
    String connected,
    String unconnected,
    List<Connection.Neighbor> neighbors,
    Optional<String> covered) {
  /// Copies the entries.
  public Connection {
    neighbors = List.copyOf(neighbors);
  }

  /// A rule with no `covered`.
  public Connection(
      Registry.Direction direction,
      String connected,
      String unconnected,
      List<Connection.Neighbor> neighbors) {
    this(direction, connected, unconnected, neighbors, Optional.empty());
  }

  /// Whether a content matches an entry of `neighbors`.
  ///
  /// @param registry the dump the plan names, which a sturdy entry reads
  public boolean connects(Content content, Registry registry) {
    return neighbors.stream().anyMatch(neighbor -> neighbor.matches(content, registry));
  }

  /// An entry of a connection rule's `neighbors`.
  public sealed interface Neighbor {
    /// Whether a content matches the entry.
    boolean matches(Content content, Registry registry);

    /// A block entry.
    ///
    /// @param block the block it matches
    /// @param when each property the block holds at the value given, none when it has no `when`
    record Block(String block, Map<String, String> when) implements Neighbor {
      /// Whether a content is of the entry's block and holds each property of its `when` at the
      /// value given.
      @Override
      public boolean matches(Content content, Registry registry) {
        return content.block().equals(block)
            && when.entrySet().stream()
                .allMatch(property ->
                    property.getValue().equals(content.properties().get(property.getKey())));
      }
    }

    /// A sturdy entry.
    ///
    /// @param face the face of the neighbor, by the direction from its cell to the face
    record Sturdy(Registry.Direction face) implements Neighbor {
      /// Whether the dump lists the content's block, does not mark it as an exception for
      /// connection, and gives the content's state the face among its sturdy faces.
      @Override
      public boolean matches(Content content, Registry registry) {
        Registry.Family listed = registry.blocks().get(content.block());

        return listed != null
            && !listed.traits().connectionException()
            && listed.traits().sturdyFacesOf(content.properties()).contains(face);
      }
    }
  }
}
