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
  /// The second owner's interface for its own tone socket.
  public interface Note {
    /// The value used to distinguish this provider from the music providers.
    long strength();
  }

  private Offers<Note> notes;

  @Override
  public void register(Registry registry) {
    var socket = new Socket<>("sample.other", new Name("tone"), Note.class);
    notes = registry.socket(socket);
    registry.offer(socket, new Name("a_1"), new Quiet());
    registry.elementKind(new ElementKind(new Name("echo"), List.of(), List.of(), List.of(), this));
  }

  @Override
  public List<Form> lower(Element element) {
    var note = notes.find(new Name("a_1")).orElse(null);
    if (notes.words().size() != 1 || note == null || note.strength() != 7) {
      throw new AssertionError("another owner's words reached this socket");
    }
    return List.of();
  }

  /// Supplies the second owner's only word.
  public static final class Quiet implements Note {
    @Override
    public long strength() {
      return 7;
    }
  }
}
