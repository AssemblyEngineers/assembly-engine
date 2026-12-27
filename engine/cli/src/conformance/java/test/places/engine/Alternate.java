package test.places.engine;

import java.util.Map;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.lowering.PartLowerer;
import org.assemblyengine.extension.api.space.Position;

/// A second release changes only the registered fallback for the scale's pad.
public final class Alternate implements Component, PartLowerer {
  @Override
  public void register(Registry registry) {
    new Entry(10).register(registry);
  }

  @Override
  public Map<Position, Part> lower(Element element) {
    return Map.of();
  }
}
