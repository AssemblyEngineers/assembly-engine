package fixture.seam_null;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.SeamCondition;
import java.util.List;

public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    registry.seamCondition(new SeamCondition(null, List.of(new Name("beam")), List.of()));
  }
}
