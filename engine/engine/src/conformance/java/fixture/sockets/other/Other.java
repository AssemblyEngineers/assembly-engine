package fixture.sockets.other;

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

/// An unrelated owner uses the same socket name and word under its own interface.
public final class Other implements Component, Lowerer {
  public interface Note {
    long strength();
  }

  private Offers<Note> notes;

  @Override
  public void register(Registry registry) {
    var socket = new Socket<>("sample.other", new Name("tone"), Note.class);
    notes = registry.socket(socket);
    registry.offer(socket, new Name("a_1"), new Quiet());
    registry.elementKind(
        new ElementKind(new Name("echo"), List.of(), List.of(), List.of(), this));
  }

  @Override
  public List<Form> lower(Element element) {
    if (notes.words().size() != 1 || notes.find(new Name("a_1")).orElse(null).strength() != 7) {
      throw new AssertionError("another owner's words reached this socket");
    }
    return List.of();
  }

  public static final class Quiet implements Note {
    @Override
    public long strength() {
      return 7;
    }
  }
}
