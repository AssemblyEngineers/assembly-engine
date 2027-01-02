package fixture.sockets.inherited;

import java.util.List;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Offers;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.Socket;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.rule.WorldView;

/// The owner exposes an inherited method and offers a value that implements another API interface.
public final class Inherited implements Component, Lowerer {
  /// The declaration is visible only in this package.
  interface Base {
    long pitch();
  }

  /// The public socket type makes the inherited method available to callers.
  public interface Tone extends Base {}

  /// Exposes the superclass file to the fixture builder.
  public static final Class<?> BASE = Base.class;

  /// The extra interface belongs to the provider, so only the socket type should reach the caller.
  public static final class Provider implements Tone, WorldView {
    @Override
    public long pitch() {
      return 4;
    }

    @Override
    public String block(int x, int y, int z) {
      throw new AssertionError("the socket does not read the world");
    }
  }

  private Offers<Tone> tones;

  @Override
  public void register(Registry registry) {
    var socket = new Socket<>("sample.music", new Name("tone"), Tone.class);
    tones = registry.socket(socket);
    registry.offer(socket, new Name("clear"), new Provider());
    registry.elementKind(new ElementKind(new Name("solo"), List.of(), List.of(), List.of(), this));
  }

  @Override
  public List<Form> lower(Element element) {
    var tone = tones.find(new Name("clear")).orElse(null);
    if (tone == null || tone instanceof WorldView || tone.pitch() != 4) {
      throw new AssertionError("the offer must expose only the public socket interface");
    }
    return List.of();
  }
}
