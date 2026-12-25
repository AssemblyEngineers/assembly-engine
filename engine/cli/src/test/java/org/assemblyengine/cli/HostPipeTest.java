package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/// The pipe between two threads of a shared host ends as a pipe between two processes does.
class HostPipeTest {
  @Test
  void carriesMoreThanItHoldsThroughToTheEndOfTheInput() throws Exception {
    var sent = new byte[300_000];
    for (int index = 0; index < sent.length; index++) sent[index] = (byte) (index * 31);
    var pipe = new HostPipe();
    Thread.ofPlatform()
        .daemon()
        .start(() -> {
          try (var output = pipe.output()) {
            output.write(sent, 0, 7);
            output.write(sent, 7, sent.length - 7);
          } catch (IOException failure) {
            throw new IllegalStateException(failure);
          }
        });

    byte[] read =
        CompletableFuture.supplyAsync(
                () -> {
                  try {
                    return pipe.input().readAllBytes();
                  } catch (IOException failure) {
                    throw new IllegalStateException(failure);
                  }
                })
            .get(30, TimeUnit.SECONDS);

    assertArrayEquals(sent, read);
    assertEquals(-1, pipe.input().read());
  }

  @Test
  void failsAWriterWhoseReaderHasEnded() {
    var pipe = new HostPipe();

    pipe.closeReader();

    assertThrows(IOException.class, () -> pipe.output().write(1));
  }
}
