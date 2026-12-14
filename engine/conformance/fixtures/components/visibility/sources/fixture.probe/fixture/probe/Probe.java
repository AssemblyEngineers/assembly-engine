package fixture.probe;

import fixture.base.api.Beam;
import java.util.List;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.space.Box;

/// Registers a name for each class that its class loader finds. A component holds no class loader,
/// so each class is named by a class literal, which this class's loader resolves when the literal
/// runs. A literal of a class the loader does not find throws when it runs and ends the load, which
/// the cases `hidden-*` show, so each name here says a literal resolved.
public final class Probe implements Component {
  private static int made;
  private static int called;

  public Probe() {
    made++;
  }

  @Override
  public void register(Registry registry) {
    called++;
    kind(registry, "made_" + made);
    kind(registry, "called_" + called);

    Object platform = List.class;
    kind(registry, "sees_platform");
    Object api = Registry.class;
    kind(registry, "sees_api");
    Object space = Box.class;
    kind(registry, "sees_space");
    Object export = Beam.class;
    kind(registry, "sees_export");
    Object own = Own.class;
    kind(registry, "sees_own");
    // Beam's own class loader resolves the name of the class Beam calls, which only its jar holds.
    kind(registry, Beam.word());
  }

  private static void kind(Registry registry, String name) {
    registry.elementKind(new ElementKind(new Name(name)));
  }
}
