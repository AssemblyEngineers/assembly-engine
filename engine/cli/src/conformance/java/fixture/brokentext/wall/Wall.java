package fixture.brokentext.wall;

import java.util.List;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.SeamCondition;

/// Registers a seam condition with a block id that holds half of a surrogate pair.
public final class Wall implements Component {
  @Override
  public void register(Registry registry) {
    Name wall = new Name("wall");
    registry.elementKind(new ElementKind(wall));
    registry.seamCondition(new SeamCondition(wall, List.of(), List.of("minecraft:\uD83D")));
  }
}
