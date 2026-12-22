package fixture.joins;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Registry;

/// A block pack of the lowering fixtures that registers nothing. Its `families.json` lists the
/// sides of the fence under `merge`, so that a design that uses it without writing them is not
/// stopped for a block that no pack describes. It is apart from `fixture.follows` because the
/// `merge` cases lock a pack of their own for the fence.
public final class Entry implements Component {
  @Override
  public void register(Registry registry) {}
}
