package fixture.bytebuffer;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import java.nio.ByteBuffer;

public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    registry.elementKind(new ElementKind(new Name("byte_buffer")));
  }

  // Reads a buffer the way a lowerer reads the bytes of a data file: every byte left, then the
  // first by index. The load never calls it.
  static int sum(ByteBuffer bytes) {
    int total = 0;
    while (bytes.remaining() > 0) {
      total += bytes.get();
    }
    return total + bytes.get(0);
  }
}
