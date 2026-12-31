package org.assemblyengine.engine.conversion.evidence;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// A lock must cover the inode observed before opening the channel.
class LockedInputTest {
  @Test
  void refusesReplacementBetweenIdentityAndAcquisition(@TempDir Path root) throws IOException {
    Path file = Files.createFile(root.resolve("serve-1"));
    String original = LockedInput.identity(file);
    var channel = FileChannel.open(file, StandardOpenOption.READ, StandardOpenOption.WRITE);
    Files.move(file, root.resolve("displaced"));
    Files.createFile(file);
    assertThrows(IOException.class, () -> LockedInput.lockLedger(file, original, channel));
    assertFalse(channel.isOpen());
    assertFalse(LockedInput.active(file));
  }
}
