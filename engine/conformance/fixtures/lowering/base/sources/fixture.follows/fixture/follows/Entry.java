package fixture.follows;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Registry;

/// A block pack of the lowering fixtures that registers nothing. Its `families.json` gives the
/// shape of the stairs and of the rail a rule that no case's blocks meet, so each keeps the shape
/// that is the default, and a design that uses them without writing one is not stopped for a block
/// that no pack describes.
public final class Entry implements Component {
  @Override
  public void register(Registry registry) {}
}
