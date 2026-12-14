package org.assemblyengine.engine.assetbuild;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;

/// Pins the bytes of the archive's zip file against the bytes Java's own zip writer gives the same
/// stored entries with the same date, on both sides of the entry count where the zip64 records
/// begin: there is none at 65,534 entries, and from 65,535 the records and the 0xFFFF counts are
/// those the platform writes.
class ZipLayoutTest {
  private static final int ONE_BELOW = 65_534;
  private static final int FIRST_WITH_ZIP64 = 65_535;
  private static final int ONE_ABOVE = 65_536;

  /// An entry of one byte, and the same entry for Java's zip writer.
  private record Made(ZipLayout.Item item, ZipEntry entry, int value) {}

  private static Made made(String name, int value) {
    byte[] bytes = {(byte) value};
    var crc = new CRC32();
    crc.update(bytes);

    var entry = new ZipEntry(name);
    entry.setMethod(ZipEntry.STORED);
    entry.setSize(bytes.length);
    entry.setCompressedSize(bytes.length);
    entry.setCrc(crc.getValue());
    // 1980-01-02 at midnight: the date 0x0022 and the time 0, which the layout writes.
    entry.setTimeLocal(LocalDateTime.of(1980, 1, 2, 0, 0));

    var item =
        new ZipLayout.Item(name, bytes.length, (int) crc.getValue(), out -> out.write(bytes));
    return new Made(item, entry, value);
  }

  private static List<Made> entries(int count) {
    var entries = new ArrayList<Made>();
    for (int i = 0; i < count; i++) {
      entries.add(made("assets/e" + i, i));
    }
    return entries;
  }

  private static byte[] ours(List<Made> entries) throws IOException {
    var bytes = new ByteArrayOutputStream();
    ZipLayout.write(entries.stream().map(Made::item).toList(), bytes);
    return bytes.toByteArray();
  }

  private static byte[] javas(List<Made> entries) throws IOException {
    var bytes = new ByteArrayOutputStream();
    try (var zip = new ZipOutputStream(bytes)) {
      for (Made made : entries) {
        zip.putNextEntry(made.entry());
        zip.write(made.value());
        zip.closeEntry();
      }
    }
    return bytes.toByteArray();
  }

  @Test
  void aSmallArchiveIsTheBytesOfJavasOwnWriterWithNamesInUtf8() throws IOException {
    var entries = List.of(made("assets/é/models/ü.json", 7), made("z", 8));

    assertArrayEquals(javas(entries), ours(entries));
  }

  @Test
  void anArchiveOneEntryBelowTheZip64CountHasNoZip64Record() throws IOException {
    List<Made> entries = entries(ONE_BELOW);
    byte[] zip = ours(entries);

    assertArrayEquals(javas(entries), zip);
    assertEquals(ONE_BELOW, endCount(zip));
  }

  @Test
  void anArchiveOfTheZip64CountHasTheZip64RecordsAndMaximalCounts() throws IOException {
    List<Made> entries = entries(FIRST_WITH_ZIP64);
    byte[] zip = ours(entries);

    assertArrayEquals(javas(entries), zip);
    assertEquals(0xFFFF, endCount(zip));
  }

  @Test
  void anArchiveOneEntryAboveTheZip64CountHasTheZip64RecordsAndMaximalCounts() throws IOException {
    List<Made> entries = entries(ONE_ABOVE);
    byte[] zip = ours(entries);

    assertArrayEquals(javas(entries), zip);
    assertEquals(0xFFFF, endCount(zip));
  }

  // The count of entries the end record holds, the last record of the file.
  private static int endCount(byte[] zip) {
    int end = zip.length - 22;
    return Byte.toUnsignedInt(zip[end + 10]) | Byte.toUnsignedInt(zip[end + 11]) << 8;
  }
}
