package fixture.own_inherited;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Registry;

/// `javac` names `java.lang.Object` for a call of a method the receiver's class inherits from it.
public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    this.hashCode();
    this.toString();
  }
}
