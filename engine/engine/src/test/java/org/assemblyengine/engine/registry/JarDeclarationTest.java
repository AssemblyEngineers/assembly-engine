package org.assemblyengine.engine.registry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;

/// Pins what a jar says about itself before the registry checks it: the id and the requirements of
/// its `component.json`, read through the steps that make the jar a zip file and no further.
class JarDeclarationTest {
  private static byte[] jar(String name, String content) throws IOException {
    byte[] data = content.getBytes(StandardCharsets.UTF_8);
    var crc = new CRC32();
    crc.update(data);
    // Stored, so that the data is in the jar as written and a test can change a byte of it.
    var entry = new ZipEntry(name);
    entry.setMethod(ZipEntry.STORED);
    entry.setSize(data.length);
    entry.setCrc(crc.getValue());

    var bytes = new ByteArrayOutputStream();
    try (var zip = new ZipOutputStream(bytes)) {
      zip.putNextEntry(entry);
      zip.write(data);
      zip.closeEntry();
    }
    return bytes.toByteArray();
  }

  private static Optional<JarDeclaration> read(String componentJson) throws IOException {
    return JarDeclaration.read(jar("component.json", componentJson));
  }

  @Test
  void aJarSaysItsIdAndTheComponentsItRequiresInTheOrderItListsThem() throws IOException {
    assertEquals(
        Optional.of(new JarDeclaration("example.apex", List.of("example.right", "example.left"))),
        read("{\"id\": \"example.apex\", \"requires\": [\"example.right\", \"example.left\"]}"));
  }

  @Test
  void aRequirementsMemberThatIsNotAnArrayOfStringsIsNoRequirement() throws IOException {
    for (String requires :
        List.of("\"example.left\"", "[1]", "[\"example.left\", 1]", "null", "{}")) {
      assertEquals(
          Optional.of(new JarDeclaration("example.apex", List.of())),
          read("{\"id\": \"example.apex\", \"requires\": " + requires + "}"),
          requires);
    }
    assertEquals(
        Optional.of(new JarDeclaration("example.apex", List.of())),
        read("{\"id\": \"example.apex\"}"));
  }

  @Test
  void aJarWithoutAnObjectWithAStringIdSaysNothing() throws IOException {
    for (String value :
        List.of(
            "{}", "{\"id\": 1}", "[]", "\"id\"", "not json", "{\"id\": \"a\", \"id\": \"b\"}")) {
      assertTrue(read(value).isEmpty(), value);
    }
  }

  @Test
  void aPartsLevelIsReadOnlyWhereItHasTheFormOfALevel() throws IOException {
    String declared = "{\"id\": \"example.apex\", \"authoring\": {\"api\": ";
    assertEquals(
        Optional.of("0.2.0"), read(declared + "\"0.2.0\"}}").orElseThrow().authoringLevel());
    for (String api : List.of("\"abc\"", "\"0.2\"", "\"00.2.0\"", "\"0.2.0 \"", "2", "null")) {
      assertEquals(
          Optional.empty(), read(declared + api + "}}").orElseThrow().authoringLevel(), api);
    }
  }

  @Test
  void aZipFileWithoutComponentJsonSaysNothing() throws IOException {
    assertTrue(JarDeclaration.read(jar("other.json", "{\"id\": \"example.apex\"}")).isEmpty());
  }

  @Test
  void bytesThatAreNoZipFileSayNothing() {
    assertTrue(JarDeclaration.read("not a zip file".getBytes(StandardCharsets.UTF_8)).isEmpty());
    assertTrue(JarDeclaration.read(new byte[0]).isEmpty());
  }

  // The registry refuses this jar for its CRC-32, so a run that adds it is refused with that
  // finding and not as a file that is no component.
  @Test
  void aJarWhoseDataHasOtherBytesThanItsCrcIsStillReadByItsDirectory() throws IOException {
    byte[] jar = jar("component.json", "{\"id\": \"example.apex\"}");
    byte[] name = "example.apex".getBytes(StandardCharsets.UTF_8);
    int at = indexOf(jar, name);
    jar[at] = 'f';

    assertEquals(
        Optional.of(new JarDeclaration("fxample.apex", List.of())), JarDeclaration.read(jar));
  }

  private static int indexOf(byte[] bytes, byte[] part) {
    for (int at = 0; at + part.length <= bytes.length; at++) {
      if (Arrays.equals(bytes, at, at + part.length, part, 0, part.length)) {
        return at;
      }
    }
    throw new AssertionError("the jar does not hold the bytes");
  }
}
