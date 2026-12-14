package org.assemblyengine.engine.assetbuild;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins the scratch file entries are kept in while sources are read: bytes are written at its end,
/// read back from any place, dropped by truncating, and the file is removed when it is closed.
class ScratchTest {
  @TempDir Path folder;

  private static byte[] read(Scratch scratch, long offset, long length) throws IOException {
    var out = new ByteArrayOutputStream();
    scratch.copy(offset, length, out);
    return out.toByteArray();
  }

  @Test
  void bytesAreReadBackFromWhereTheyWereWrittenAndNotFromTheStart() throws IOException {
    try (Scratch scratch = Scratch.create(folder)) {
      scratch.append(new byte[] {1, 2, 3, 4, 5}, 5);
      scratch.append(new byte[] {9, 8, 7, 6}, 3);

      assertEquals(8, scratch.size());
      assertArrayEquals(new byte[] {4, 5, 9}, read(scratch, 3, 3));
      assertArrayEquals(new byte[] {8, 7}, read(scratch, 6, 2));
    }
  }

  @Test
  void aTruncatedFileTakesTheNextBytesFromTheCutAndReadsNoneBeyondIt() throws IOException {
    try (Scratch scratch = Scratch.create(folder)) {
      scratch.append(new byte[] {1, 2, 3, 4, 5, 6}, 6);

      scratch.truncate(2);
      scratch.append(new byte[] {7, 7}, 2);

      assertEquals(4, scratch.size());
      assertArrayEquals(new byte[] {1, 2, 7, 7}, read(scratch, 0, 4));
    }
  }

  @Test
  void theFileLiesInTheFolderAndClosingItRemovesIt() throws IOException {
    Path file;
    try (Scratch scratch = Scratch.create(folder)) {
      file = scratch.path();
      assertTrue(Files.isRegularFile(file));
      assertEquals(folder, file.getParent());
    }

    assertFalse(Files.exists(file));
  }
}
