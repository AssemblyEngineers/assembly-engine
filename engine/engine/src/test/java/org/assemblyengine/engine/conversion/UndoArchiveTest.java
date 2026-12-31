package org.assemblyengine.engine.conversion;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.conversion.evidence.ArchiveEntry;
import org.assemblyengine.engine.conversion.evidence.UndoArchive;
import org.assemblyengine.engine.core.EngineIoException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Check the archive independently of publication and recovery.
class UndoArchiveTest {
  @TempDir Path root;

  private Path pack() {
    return root.resolve(".ae-world/undo.pack");
  }

  /// Bind the supplied bytes even for malformed archives so each check is exercised.
  private WorldLayout layout(byte[] bytes) throws IOException {
    Files.createDirectories(pack().getParent());
    Files.createDirectories(root.resolve("bay"));
    Files.writeString(root.resolve("world.ae"), "world hall { format = 2 language = 1 }");
    Files.writeString(
        root.resolve("bay/assembly.ae"),
        "assembly bay { dimension = \"minecraft:overworld\" bounds = { min = [0,0,0] max = [1,1,1] } }");
    Files.writeString(
        pack().resolveSibling("format.json"),
        "{\"features\":[],\"format\":2,\"legacy\":{\"acceptances\":0,\"archive\":\""
            + Fingerprint.of(bytes)
            + "\",\"assembly\":\"bay\",\"manifest\":null,\"plans\":{},\"receipts\":0},\"world\":\"hall\"}");
    Files.write(pack(), bytes);
    return WorldLayout.open(root);
  }

  /// Supply the complete inventory including empty directories.
  private byte[] archive(Path source) throws IOException {
    var entries = new java.util.ArrayList<ArchiveEntry>();
    try (var paths = Files.walk(source)) {
      for (var path : paths.filter(p -> !p.equals(source)).toList()) {
        entries.add(ArchiveEntry.inspect(source, source.relativize(path).toString()));
      }
    }
    entries.sort(java.util.Comparator.comparing(ArchiveEntry::path, CodePointOrder.INSTANCE));
    var bytes = new ByteArrayOutputStream();
    UndoArchive.write(source, entries, bytes);
    return bytes.toByteArray();
  }

  /// The fixture fixes both the archive length and the fingerprint.
  @Test
  void matchesTheIndependentDoorwayArchive() throws IOException {
    Path fixtures = Path.of(System.getProperty("assembly.fixtureRoot"));
    Path source = root.resolve("source");
    for (String path :
        List.of(
            "plan-directory/door-and-floor-removed",
            "receipt/doorway-twice/receipts/r-000000000001",
            "index/merged-doorway/index")) {
      Path base = fixtures.resolve(path);
      Path target =
          source.resolve(
              path.startsWith("receipt")
                  ? "receipts/r-000000000001"
                  : path.startsWith("index") ? "index" : "");
      Files.createDirectories(target);
      try (var paths = Files.walk(base)) {
        for (Path file : paths.filter(p -> !p.equals(base)).toList()) {
          Files.copy(file, target.resolve(base.relativize(file)));
        }
      }
    }
    byte[] bytes = archive(source);
    assertEquals(14054, bytes.length);
    assertEquals(
        "sha256:f2f6dd4a84d1c8b5ec2b80f90785edf453e0b100b663f306580d1d75f22782f7",
        Fingerprint.of(bytes).text());
    assertArrayEquals(
        Files.readAllBytes(source.resolve("site.ae")),
        UndoArchive.originalHeader(layout(bytes)).orElseThrow());
  }

  /// Damage to a later file must block access to the header.
  @Test
  void checksEveryByteEvenAfterTheHeader() throws IOException {
    Path source = Files.createDirectory(root.resolve("source"));
    Files.createDirectory(source.resolve("empty"));
    byte[] header = "site hall { uses = [\"fixture.parts\"] }\r\n".getBytes(StandardCharsets.UTF_8);
    Files.write(source.resolve("site.ae"), header);
    Files.write(source.resolve("z"), new byte[32769]);
    byte[] bytes = archive(source);
    var world = layout(bytes);
    assertArrayEquals(header, UndoArchive.originalHeader(world).orElseThrow());
    Files.delete(pack());
    assertTrue(UndoArchive.originalHeader(world).isEmpty());
    for (int length : List.of(0, 8, 15, 16, bytes.length - 1, bytes.length + 1)) {
      Files.write(pack(), Arrays.copyOf(bytes, length));
      assertThrows(EngineIoException.class, () -> UndoArchive.originalHeader(world));
    }
    bytes[bytes.length - 1] = 1;
    Files.write(pack(), bytes);
    assertThrows(EngineIoException.class, () -> UndoArchive.originalHeader(world));
    assertThrows(EngineIoException.class, () -> UndoArchive.originalHeader(layout(bytes)));
    Files.delete(pack());
    Files.createSymbolicLink(pack(), source.resolve("site.ae"));
    assertThrows(EngineIoException.class, () -> UndoArchive.originalHeader(world));
    assertThrows(IOException.class, () -> archive(root));
  }

  /// A matching enclosing digest cannot excuse unsafe entries.
  @Test
  void refusesInvalidInventoriesEvenWithMatchingArchiveDigest() throws IOException {
    String header =
        "{\"fingerprint\":\""
            + Fingerprint.of(new byte[0])
            + "\",\"kind\":\"file\",\"path\":\"site.ae\",\"size\":0}";
    String dir = "{\"fingerprint\":null,\"kind\":\"directory\",\"path\":\"a\",\"size\":0}";
    for (String invalid :
        List.of(
            "[]",
            "[ " + header + "]",
            "[" + header + "," + header + "]",
            "[" + header + "," + dir + "]",
            "[" + dir + "," + dir.replace("\"a\"", "\"A\"") + "," + header + "]",
            "[" + header + "," + dir.replace("\"a\"", "\"site.ae/x\"") + "]",
            "[" + dir.replace("\"a\"", "\"../x\"") + "," + header + "]",
            "[" + dir.replace("\"a\"", "\"/x\"") + "," + header + "]",
            "[" + dir.replace("directory", "link") + "," + header + "]",
            "[" + header.replace(":0", ":9223372036854775807") + "]",
            "[" + header.replace(":0", ":-1") + "]",
            "[" + header.replace(":0", ":0,\"x\":0") + "]")) {
      byte[] json = invalid.getBytes(StandardCharsets.UTF_8);
      byte[] bytes =
          ByteBuffer.allocate(16 + json.length)
              .put("AEUNDO02".getBytes(StandardCharsets.US_ASCII))
              .putLong(json.length)
              .put(json)
              .array();
      assertThrows(
          EngineIoException.class, () -> UndoArchive.originalHeader(layout(bytes)), invalid);
    }
  }
}
