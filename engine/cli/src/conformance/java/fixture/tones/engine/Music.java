package fixture.tones.engine;

import java.util.List;
import java.util.Map;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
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
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// The Engine maps the solver's word to a cell. The authoring interface supplies the word itself.
public final class Music implements Component {
  /// The Engine's offer determines the position of a solved note.
  public interface Tone {
    Socket<Tone> SOCKET = new Socket<>("sample.music", new Name("tone"), Tone.class);

    long position();
  }

  private static final Name ANSWER = new Name("answer");

  @Override
  public void register(Registry registry) {
    var tones = registry.socket(Tone.SOCKET);
    registry.socket(new Socket<>("sample.music", new Name("empty"), Tone.class));
    registry.socket(new Socket<>("sample.music", new Name("engine"), Tone.class));
    var role =
        registry.role(new RoleDeclaration(new Name("body"), SpatialClass.BODY, Scope.UNSCOPED));
    registry.elementKind(
        new ElementKind(
            new Name("note"),
            List.of(Member.solvedDataFile(ANSWER)),
            List.of(),
            List.of(),
            new Lower(role, tones)));
  }

  /// Retain the view through registration and consult the provider only when lowering.
  private static final class Lower implements Lowerer {
    private final Role role;
    private final Offers<Tone> tones;

    Lower(Role role, Offers<Tone> tones) {
      this.role = role;
      this.tones = tones;
    }

    @Override
    public List<Form> lower(Element element) throws LoweringRefusal {
      if (!element.has(ANSWER)) throw new LoweringRefusal("missing_solution");
      var word = new Name(element.dataFile(ANSWER).get() == 1 ? "soft" : "clear");
      var tone = tones.find(word).orElse(null);
      if (tone == null) throw new LoweringRefusal("missing_tone");
      var at = new Position(tone.position(), 64, 0);
      var stone = new BlockState("minecraft:stone", Map.of());
      return List.of(new Form.Solid(new Box(at, at), Part.of(role, "stone", stone)));
    }
  }
}
