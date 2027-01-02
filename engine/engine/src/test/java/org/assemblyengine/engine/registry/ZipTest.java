package org.assemblyengine.engine.registry;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.reader.Reading;
import org.junit.jupiter.api.Test;

/// Pins which compressed entries are read, and which are a damaged jar. Each jar holds one entry,
/// so its local header starts the file and its central directory header is found by its signature.
class ZipTest {
  private static final String NAME = "org/";
  private static final int DATA = 30 + NAME.length();
  private static final int COMPRESSED_SIZE = 20;
  private static final int SIZE = 24;

  /// A jar with one entry, compressed as `ZipOutputStream` does by default.
  private static byte[] jar(String content) throws IOException {
    var bytes = new ByteArrayOutputStream();
    try (var zip = new ZipOutputStream(bytes)) {
      zip.putNextEntry(new ZipEntry(NAME));
      zip.write(content.getBytes(StandardCharsets.UTF_8));
      zip.closeEntry();
    }
    return bytes.toByteArray();
  }

  private static int central(byte[] jar) {
    for (int at = 0; at + 4 <= jar.length; at++) {
      if (jar[at] == 'P' && jar[at + 1] == 'K' && jar[at + 2] == 1 && jar[at + 3] == 2) {
        return at;
      }
    }
    throw new AssertionError("the jar has no central directory header");
  }

  private static void assertDamaged(byte[] jar) {
    var refused = assertInstanceOf(Reading.Refused.class, Zip.read(jar));
    assertEquals(Cause.NOT_A_ZIP, refused.refusal().cause());
    assertEquals(Optional.of(NAME), Zip.unreadable(jar));
  }

  @Test
  void aCompressedEmptyEntryIsReadAsAnEmptyEntry() throws IOException {
    byte[] jar = jar("");
    assertEquals(8, jar[8], "the entry is compressed");

    var accepted = assertInstanceOf(Reading.Accepted.class, Zip.read(jar));

    var entries = (Zip.Entries) accepted.value();
    assertEquals(List.of(NAME), entries.names());
    assertArrayEquals(new byte[0], entries.data().get(NAME));
    assertEquals(Optional.empty(), Zip.unreadable(jar));
  }

  @Test
  void aStreamThatIsNoDeflateStreamIsRefused() throws IOException {
    byte[] jar = jar("");
    jar[DATA] = (byte) 0xff;

    assertDamaged(jar);
  }

  // The first block no longer says that it is the last one, so the stream ends before its end.
  @Test
  void anEmptyStreamThatDoesNotEndIsRefused() throws IOException {
    byte[] jar = jar("");
    jar[DATA] = 2;

    assertDamaged(jar);
  }

  @Test
  void aStreamCutOffIsRefused() throws IOException {
    for (String content : List.of("", "the data of an entry")) {
      byte[] jar = jar(content);
      jar[central(jar) + COMPRESSED_SIZE]--;

      assertDamaged(jar);
    }
  }

  @Test
  void anEntryThatIsLongerOrShorterThanItsSizeIsRefused() throws IOException {
    byte[] longer = jar("data");
    longer[central(longer) + SIZE]--;
    byte[] shorter = jar("data");
    shorter[central(shorter) + SIZE]++;
    byte[] empty = jar("");
    empty[central(empty) + SIZE]++;

    assertDamaged(longer);
    assertDamaged(shorter);
    assertDamaged(empty);
  }
}
