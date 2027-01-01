package fixture.music;

import java.util.List;
import org.assemblyengine.extension.api.Aspect;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

/// The reader exports its identifiers for other components to claim.
public final class Music implements Component {
  public static final Aspect.Id TUNABLE = new Aspect.Id("sample.music", new Name("tunable"));
  public static final Aspect.Id PITCHED = new Aspect.Id("sample.music", new Name("pitched"));

  @Override
  public void register(Registry registry) {
    var pitch = new Aspect.Need(new Name("pitch"), Member.Type.INTEGER);
    var tones = new Aspect.Need(new Name("tones"), Member.Type.INTEGERS);
    registry.aspect(new Aspect(TUNABLE, List.of(tones, pitch)));
    registry.aspect(new Aspect(PITCHED, List.of(pitch)));
  }
}
