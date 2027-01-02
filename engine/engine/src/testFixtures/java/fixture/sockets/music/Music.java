package fixture.sockets.music;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Offers;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleDeclaration;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.Socket;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// Each word supplies one cell. The tag records the word and the position records its pitch.
public final class Music implements Component, Lowerer {
  private Offers<Tone> tones;
  private Role role;

  /// The exported interface of the tone socket.
  public interface Tone {
    Socket<Tone> SOCKET = new Socket<>("sample.music", new Name("tone"), Tone.class);

    /// The x coordinate of the cell this word supplies.
    long pitch();
  }

  /// A distinct interface with the same method signature as [Tone].
  public interface OtherTone {
    /// The pitch an incompatible declaration would supply.
    long pitch();
  }

  @Override
  public void register(Registry registry) {
    tones = registry.socket(Tone.SOCKET);
    role = registry.role(new RoleDeclaration(new Name("note"), SpatialClass.BODY, Scope.UNSCOPED));
    registry.elementKind(new ElementKind(new Name("chord"), List.of(), List.of(), List.of(), this));
  }

  @Override
  public List<Form> lower(Element element) {
    if (tones.find(new Name("absent")).isPresent()) throw new AssertionError("unexpected word");
    var forms = new ArrayList<Form>();
    for (Name word : tones.words()) {
      var tone = tones.find(word).orElse(null);
      if (tone == null) throw new AssertionError("listed word has no offer");
      var at = new Position(tone.pitch(), 0, 0);
      var stone = new BlockState("minecraft:stone", Map.of());
      forms.add(new Form.Solid(new Box(at, at), Part.of(role, word.text(), stone)));
    }
    return forms;
  }
}
