package fixture.tones.authoring;

import java.nio.ByteBuffer;
import java.util.List;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.SolverDeclaration;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Socket;

/// The solver returns the byte offered through the authoring socket.
public final class Music implements Authoring {
  /// The authoring side shares a name with the Engine's tone socket.
  public interface Voice {
    Socket<Voice> SOCKET = new Socket<>("sample.music", new Name("tone"), Voice.class);

    byte note();
  }

  @Override
  public void register(AuthoringRegistry registry) {
    var tones = registry.socket(Voice.SOCKET);
    var empty = registry.socket(new Socket<>("sample.music", new Name("empty"), Voice.class));
    var local = new Socket<>("sample.music", new Name("tools"), Voice.class);
    var tools = registry.socket(local);
    registry.offer(local, new Name("solo"), () -> 3);
    registry.solver(
        new SolverDeclaration(
            new Name("tune"),
            List.of(new Name("note")),
            (_, _) -> {
              if (!empty.words().isEmpty() || !tools.words().equals(List.of(new Name("solo")))) {
                throw new IllegalStateException("unexpected local offers");
              }
              byte note = tones.find(new Name("soft")).orElseThrow().note();
              return new Solution(
                  new Name("answer"), ByteBuffer.wrap(new byte[] {note}), "tuned", List.of());
            }));
  }

  /// This interface links until the proxy inspects its checked exceptions.
  public interface BrokenVoice {
    Socket<BrokenVoice> SOCKET = new Socket<>("sample.music", new Name("broken"), BrokenVoice.class);

    byte note() throws Missing;
  }

  /// Deliberately omitted from the owner's archive.
  public static final class Missing extends Exception {
    private static final long serialVersionUID = 1L;
  }

  /// Register a working solver alongside the broken interface.
  public static final class Broken implements Authoring {
    @Override
    public void register(AuthoringRegistry registry) {
      new Music().register(registry);
      registry.socket(BrokenVoice.SOCKET);
    }
  }

  /// A caught early read must still refuse the load.
  public static final class Early implements Authoring {
    @Override
    public void register(AuthoringRegistry registry) {
      var tones = registry.socket(Voice.SOCKET);
      try {
        tones.words();
      } catch (IllegalStateException expected) {
        return;
      }
      throw new IllegalStateException("premature publication");
    }
  }

  /// The opener supplies the word that the Engine received from another component.
  public static final class Own implements Authoring {
    @Override
    public void register(AuthoringRegistry registry) {
      registry.socket(Voice.SOCKET);
      registry.offer(Voice.SOCKET, new Name("soft"), () -> 1);
    }
  }
}
