package fixture.sockets.cases;

import fixture.sockets.music.Music.OtherTone;
import fixture.sockets.music.Music.Tone;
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

/// Each entry is packed separately, so all checks run under the lock's class loaders.
public final class Cases {
  private Cases() {}

  public sealed interface Closed permits ClosedSocket {}

  public static final class ClosedSocket implements Component, Closed {
    @Override
    public void register(Registry registry) {
      registry.socket(new Socket<>("sample.music", new Name("tone"), Closed.class));
    }
  }

  public static final class MustNotRun implements Component {
    @Override
    public void register(Registry registry) {
      throw new AssertionError("the level check must precede registration");
    }
  }

  public static final class WrongOpener implements Component {
    @Override
    public void register(Registry registry) {
      registry.socket(Tone.SOCKET);
    }
  }

  public static final class Unopened implements Component, Tone {
    @Override
    public void register(Registry registry) {
      registry.offer(
          new Socket<>("sample.music", new Name("missing"), Tone.class), new Name("soft"), this);
    }

    @Override
    public long pitch() {
      return 0;
    }
  }

  public static final class DuplicateOpening implements Component {
    @Override
    public void register(Registry registry) {
      registry.socket(Tone.SOCKET);
      registry.socket(Tone.SOCKET);
    }
  }

  public static final class ConflictingTypes implements Component {
    @Override
    public void register(Registry registry) {
      registry.socket(Tone.SOCKET);
      registry.socket(new Socket<>("sample.music", new Name("tone"), OtherTone.class));
    }
  }

  public static final class WrongInterface implements Component, OtherTone {
    @Override
    public void register(Registry registry) {
      registry.offer(
          new Socket<>("sample.music", new Name("tone"), OtherTone.class), new Name("soft"), this);
    }

    @Override
    public long pitch() {
      return 0;
    }
  }

  public static final class NotAnInterface implements Component {
    @Override
    public void register(Registry registry) {
      registry.socket(new Socket<>("sample.music", new Name("tone"), NotAnInterface.class));
    }
  }

  public static final class NonPublic implements Component {
    public static final Class<?> TYPE = Hidden.class;

    interface Hidden {
      long pitch();
    }

    @Override
    public void register(Registry registry) {
      registry.socket(new Socket<>("sample.music", new Name("tone"), Hidden.class));
    }
  }

  public static final class ForeignType implements Component {
    @Override
    public void register(Registry registry) {
      registry.socket(new Socket<>("sample.music", new Name("tone"), Component.class));
    }
  }

  public static final class WrongValue implements Component {
    @Override
    @SuppressWarnings({"rawtypes", "unchecked"})
    public void register(Registry registry) {
      Socket raw = Tone.SOCKET;
      registry.offer(raw, new Name("soft"), this);
    }
  }

  public static final class EarlyWords implements Component {
    @Override
    public void register(Registry registry) {
      Offers<Tone> tones = registry.socket(Tone.SOCKET);
      try {
        tones.words();
        throw new AssertionError("words were available during registration");
      } catch (IllegalStateException _) {
        // Catching the refusal must not make this load publishable.
      }
    }
  }

  public static final class UncaughtRead implements Component {
    @Override
    public void register(Registry registry) {
      registry.socket(Tone.SOCKET).words();
    }
  }

  public static final class EarlyFind implements Component {
    @Override
    public void register(Registry registry) {
      Offers<Tone> tones = registry.socket(Tone.SOCKET);
      try {
        tones.find(new Name("soft"));
        throw new AssertionError("a lookup ran during registration");
      } catch (IllegalStateException _) {
        // The load must still report the early lookup.
      }
    }
  }

  public static final class Repeat implements Component, Tone {
    @Override
    public void register(Registry registry) {
      registry.offer(Tone.SOCKET, new Name("soft"), this);
      registry.offer(Tone.SOCKET, new Name("soft"), this);
    }

    @Override
    public long pitch() {
      return 0;
    }
  }

  public static final class Nulls implements Component, Tone {
    @Override
    public void register(Registry registry) {
      try {
        registry.socket(null);
        throw new AssertionError("accepted a null socket");
      } catch (NullPointerException _) {
        // Null arguments fail at the call, before a declaration is recorded.
      }
      try {
        registry.offer(null, new Name("soft"), this);
        throw new AssertionError("accepted a null offer socket");
      } catch (NullPointerException _) {
        // The offer also needs a socket.
      }
      try {
        registry.offer(Tone.SOCKET, null, this);
        throw new AssertionError("accepted a null word");
      } catch (NullPointerException _) {
        // No unnamed offer is recorded.
      }
      try {
        registry.offer(Tone.SOCKET, new Name("soft"), null);
        throw new AssertionError("accepted a null implementation");
      } catch (NullPointerException _) {
        // No missing implementation is recorded.
      }
    }

    @Override
    public long pitch() {
      return 0;
    }
  }

  public static final class Self implements Component, Tone, Lowerer {
    private Offers<Tone> tones;
    private Registry registry;

    @Override
    public void register(Registry registry) {
      this.registry = registry;
      tones = registry.socket(Tone.SOCKET);
      registry.offer(Tone.SOCKET, new Name("soft"), this);
      registry.elementKind(
          new ElementKind(new Name("solo"), List.of(), List.of(), List.of(), this));
    }

    @Override
    public long pitch() {
      return 3;
    }

    @Override
    public List<Form> lower(Element element) {
      if (tones.words().size() != 1 || tones.find(new Name("soft")).orElse(null).pitch() != 3) {
        throw new AssertionError("the owner's offer was lost");
      }
      try {
        registry.socket(null);
        throw new AssertionError("accepted a late opening");
      } catch (IllegalStateException _) {
        // A closed registry checks the lifetime before the argument.
      }
      try {
        registry.offer(null, null, null);
        throw new AssertionError("accepted a late offer");
      } catch (IllegalStateException _) {
        // The same lifetime applies to offers.
      }
      return List.of();
    }
  }
}
