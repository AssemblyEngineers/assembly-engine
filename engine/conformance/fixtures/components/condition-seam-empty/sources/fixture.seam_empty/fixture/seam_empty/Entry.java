package fixture.seam_empty;

import java.util.List;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.SeamCondition;

public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    Name beam = new Name("beam");
    registry.elementKind(new ElementKind(beam));
    registry.seamCondition(new SeamCondition(beam, List.of(), List.of()));
  }
}
