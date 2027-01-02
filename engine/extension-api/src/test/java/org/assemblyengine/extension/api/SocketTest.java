package org.assemblyengine.extension.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.List;
import org.junit.jupiter.api.Test;

/// Declaration checks and the behavior of a registry without socket support.
class SocketTest {
  /// An interface supplied by the opener.
  public interface Tone {
    /// The pitch the provider supplies.
    long pitch();
  }

  @Test
  void aDeclarationRequiresAnOwnerANameAndAType() {
    var name = new Name("tone");
    var socket = new Socket<>("sample.music_2", name, Tone.class);
    assertEquals("sample.music_2", socket.component());
    assertEquals(name, socket.name());
    assertEquals(Tone.class, socket.type());
    assertThrows(NullPointerException.class, () -> new Socket<>(null, name, Tone.class));
    assertThrows(NullPointerException.class, () -> new Socket<>("sample", null, Tone.class));
    assertThrows(NullPointerException.class, () -> new Socket<>("sample", name, null));
    for (String invalid : List.of("", ".sample", "sample.", "sample..music", "sample.Music", "2")) {
      assertThrows(IllegalArgumentException.class, () -> new Socket<>(invalid, name, Tone.class));
    }
  }

  @Test
  void aRegistryWithoutSocketSupportRefusesBothOperations() throws NoSuchMethodException {
    Registry registry =
        (Registry)
            Proxy.newProxyInstance(
                Registry.class.getClassLoader(),
                new Class<?>[] {Registry.class},
                InvocationHandler::invokeDefault);
    var socket = new Socket<>("sample.music", new Name("tone"), Tone.class);
    var word = new Name("clear");
    Tone tone = () -> 440;
    assertThrows(UnsupportedOperationException.class, () -> registry.socket(socket));
    assertThrows(UnsupportedOperationException.class, () -> registry.offer(socket, word, tone));
    assertThrows(NullPointerException.class, () -> registry.socket(null));
    assertThrows(NullPointerException.class, () -> registry.offer(null, word, tone));
    assertThrows(NullPointerException.class, () -> registry.offer(socket, null, tone));
    // Exercise a caller that bypasses the generic non-null contract.
    var offer = Registry.class.getMethod("offer", Socket.class, Name.class, Object.class);
    var failure =
        assertThrows(
            InvocationTargetException.class, () -> offer.invoke(registry, socket, word, null));
    assertInstanceOf(NullPointerException.class, failure.getCause());
  }
}
