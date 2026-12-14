package org.assemblyengine.extension.api.lowering;

import java.util.List;
import java.util.Objects;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Position;

/// A position that a form is placed by. A lowerer never reads the world, so an anchor that names
/// another element's mark or the ground is resolved by the engine.
public sealed interface Anchor {
  /// The position given.
  ///
  /// @param position the position
  record At(Position position) implements Anchor {
    /// Checks the position.
    ///
    /// @throws NullPointerException when the position is null
    public At {
      Objects.requireNonNull(position, "an anchor needs a position");
    }
  }

  /// The position of a mark that another element's forms publish.
  ///
  /// @param element the name of the extension element whose forms hold the mark
  /// @param mark the name of the mark
  record Named(Name element, Name mark) implements Anchor {
    /// Checks the names.
    ///
    /// @throws NullPointerException when a name is null
    public Named {
      Objects.requireNonNull(element, "a named anchor needs an element");
      Objects.requireNonNull(mark, "a named anchor needs a mark");
    }
  }

  /// The first ground cell below another anchor: the first cell down its column whose block is
  /// neither `minecraft:air` nor one of the blocks it passes.
  ///
  /// @param from the anchor the read starts at, whose own cell it does not read
  /// @param passes the resource ids of the blocks the read passes as if they were air
  record GroundBelow(Anchor from, List<String> passes) implements Anchor {
    /// Checks the anchor and copies the blocks.
    ///
    /// @throws NullPointerException when the anchor, the list or a block in it is null
    public GroundBelow {
      Objects.requireNonNull(from, "a ground anchor needs an anchor to start at");
      passes = List.copyOf(passes);
    }
  }
}
