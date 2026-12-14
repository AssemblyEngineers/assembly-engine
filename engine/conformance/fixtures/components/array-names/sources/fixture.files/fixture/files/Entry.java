package fixture.files;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    Object[] files = new java.io.File[1][];
    registry.elementKind(new ElementKind(new Name("files_" + files.length)));
  }
}
