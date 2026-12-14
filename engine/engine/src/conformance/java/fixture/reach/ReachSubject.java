package fixture.reach;

import org.assemblyengine.engine.core.EngineFault;

/// A component class that names an application class.
public final class ReachSubject {
  private ReachSubject() {}

  public static Object type() {
    return EngineFault.class;
  }
}
