package org.assemblyengine.build.fixtures;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.NavigableMap;
import java.util.TreeMap;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.assemblyengine.build.reference.ReferenceJson;
import org.junit.jupiter.api.Test;

/// The model of the assets build gate writes the zip file the contract lays out. A writer of the
/// Java platform gives the same bytes for stored entries dated the day the contract names, so the
/// layout is one an implementation can write with the tools it has.
class AssetsBuildModelTest {
  @Test
  void theLayoutOfTheContractIsTheBytesTheJavaZipWriterGivesStoredEntries() throws IOException {
    NavigableMap<String, AssetsBuildModel.Content> entries =
        new TreeMap<>(ReferenceJson::compareCodePoints);
    entries.put(
        "assembly-assets.json",
        new AssetsBuildModel.Literal("{\"game\":\"1.20.1\"}".getBytes(StandardCharsets.UTF_8)));
    entries.put(
        "assets/a-b/models/x.json",
        new AssetsBuildModel.Literal("x".getBytes(StandardCharsets.UTF_8)));
    entries.put("assets/a/models/x.json", new AssetsBuildModel.Literal(new byte[0]));

    var model = new ByteArrayOutputStream();
    AssetsBuildModel.writeZip(entries, model);
    var java = new ByteArrayOutputStream();
    try (var zip = new ZipOutputStream(java)) {
      for (var entry : entries.entrySet()) {
        byte[] bytes = ((AssetsBuildModel.Literal) entry.getValue()).bytes();
        var checksum = new CRC32();
        checksum.update(bytes);
        var zipEntry = new ZipEntry(entry.getKey());
        zipEntry.setMethod(ZipEntry.STORED);
        zipEntry.setSize(bytes.length);
        zipEntry.setCompressedSize(bytes.length);
        zipEntry.setCrc(checksum.getValue());
        zipEntry.setTimeLocal(LocalDateTime.of(1980, 1, 2, 0, 0));
        zip.putNextEntry(zipEntry);
        zip.write(bytes);
        zip.closeEntry();
      }
    }

    assertArrayEquals(java.toByteArray(), model.toByteArray());
  }

  // From 65,535 entries the Java platform's writer adds the zip64 end record and locator, and the
  // plain end record holds 0xFFFF for both counts. The layout is the same from the same count.
  @Test
  void theLayoutAroundTheZip64ThresholdIsTheBytesTheJavaZipWriterGives() throws IOException {
    for (int count : new int[] {65_534, 65_535, 65_536}) {
      NavigableMap<String, AssetsBuildModel.Content> entries =
          new TreeMap<>(ReferenceJson::compareCodePoints);
      for (int i = 0; i < count; i++) {
        entries.put(
            "e" + "0".repeat(6 - Integer.toString(i).length()) + i,
            new AssetsBuildModel.Literal(new byte[0]));
      }

      var model = new ByteArrayOutputStream();
      AssetsBuildModel.writeZip(entries, model);
      var java = new ByteArrayOutputStream();
      try (var zip = new ZipOutputStream(java)) {
        for (String name : entries.keySet()) {
          var zipEntry = new ZipEntry(name);
          zipEntry.setMethod(ZipEntry.STORED);
          zipEntry.setSize(0);
          zipEntry.setCompressedSize(0);
          zipEntry.setCrc(0);
          zipEntry.setTimeLocal(LocalDateTime.of(1980, 1, 2, 0, 0));
          zip.putNextEntry(zipEntry);
          zip.closeEntry();
        }
      }

      assertArrayEquals(java.toByteArray(), model.toByteArray(), count + " entries");
    }
  }

  @Test
  void aRunOfZeroBytesIsWrittenAndCountedAsTheBytesItStandsFor() throws IOException {
    NavigableMap<String, AssetsBuildModel.Content> run =
        new TreeMap<>(ReferenceJson::compareCodePoints);
    run.put("zeros.bin", new AssetsBuildModel.Zeros(3_000_000));
    NavigableMap<String, AssetsBuildModel.Content> written =
        new TreeMap<>(ReferenceJson::compareCodePoints);
    written.put("zeros.bin", new AssetsBuildModel.Literal(new byte[3_000_000]));

    assertEquals(AssetsBuildModel.fingerprint(written), AssetsBuildModel.fingerprint(run));
  }
}
