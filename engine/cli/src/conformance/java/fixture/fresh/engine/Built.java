package fixture.fresh.engine;

import java.util.List;
import java.util.Map;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleDeclaration;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// A trace whose accepted width locates one block in the fixture's first chunk.
public final class Built implements Component {
  @Override
  public void register(Registry registry) {
    Role body =
        registry.role(new RoleDeclaration(new Name("body"), SpatialClass.BODY, Scope.UNSCOPED));
    Entry.register(registry, "small", new Trace(body));
  }

  /// The ordinary digest check still applies before the lowerer uses the saved width.
  private static final class Trace implements Lowerer {
    private final Role body;

    Trace(Role body) {
      this.body = body;
    }

    @Override
    public List<Form> lower(Element element) throws LoweringRefusal {
      new Entry().lower(element);
      // The fixture width is 3, so the last byte of the big-endian word gives its position.
      long width = element.dataFile(new Name("answer")).get(39);
      var position = new Position(width, 64, 0);
      var stone = new BlockState("minecraft:stone", Map.of());
      return List.of(new Form.Solid(new Box(position, position), Part.of(body, "trace", stone)));
    }
  }
}
