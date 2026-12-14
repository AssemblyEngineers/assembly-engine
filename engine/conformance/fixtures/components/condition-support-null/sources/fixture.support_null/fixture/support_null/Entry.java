package fixture.support_null;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.SupportCondition;
import org.assemblyengine.extension.api.space.Side;
import java.util.List;

public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    registry.supportCondition(
        new SupportCondition(
            new Name("beam"),
            null,
            Side.DOWN,
            List.of("minecraft:stone"),
            SupportCondition.SturdyFace.DOES_NOT_MEET));
  }
}
