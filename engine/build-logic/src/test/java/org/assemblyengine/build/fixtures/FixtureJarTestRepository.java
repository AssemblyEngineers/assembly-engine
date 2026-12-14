package org.assemblyengine.build.fixtures;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.zip.CRC32;

/// Supplies a small archive recipe whose expected ZIP bytes are specified independently.
final class FixtureJarTestRepository {
  static final String RESOURCE = "engine/conformance/jar-inputs/value.txt";
  static final String ENTRY = "payload.txt";
  static final String PAYLOAD = "fixture\n";

  private final Path repository;
  private final Path output;
  private final Path work;
  private final String jar;

  FixtureJarTestRepository(Path root) throws IOException {
    repository = root.resolve("repository");
    output = root.resolve("output");
    work = root.resolve("compiler");
    jar = "example/site/.ae/components/" + digest(expected(PAYLOAD)) + ".jar";
    write(RESOURCE, PAYLOAD);
    write("engine/conformance/fixtures/example/site/case.txt", "A source-built archive.\n");
    write("engine/conformance/jars.json", recipe());
    write("engine/conformance/jar-inputs/inventory.json", """
        {"format":1,"artifacts":[{"path":"engine/conformance/fixtures/%s","classification":"generated","sha256":"%s","reason":"source recipe"}]}
        """.formatted(jar, digest(expected(PAYLOAD))));
  }

  Path repository() {
    return repository;
  }

  Path output() {
    return output;
  }

  Path work() {
    return work;
  }

  Path archive() {
    return output.resolve(jar);
  }

  String jar() {
    return jar;
  }

  Path manifest() {
    return repository.resolve("engine/conformance/jars.json");
  }

  void write(String relative, String text) throws IOException {
    Path file = repository.resolve(relative);
    Files.createDirectories(file.getParent());
    Files.writeString(file, text, StandardCharsets.UTF_8);
  }

  /// Defines one stored entry with every ZIP metadata field fixed explicitly.
  String recipe() {
    return """
        {
          "format": 1,
          "units": {},
          "archives": {
            "sample": {
              "entries": [{
                "name": "payload.txt",
                "data": {"file": "engine/conformance/jar-inputs/value.txt"},
                "metadata": {
                  "madeBy": 20, "needed": 20, "flags": 2048, "method": 0,
                  "dosTime": 0, "dosDate": 33,
                  "localExtra": "", "centralExtra": "", "comment": "",
                  "internalAttributes": 0, "externalAttributes": 0, "descriptor": "none"
                },
                "transformations": []
              }],
              "comment": ""
            }
          },
          "outputs": [{"path": "%s", "case": "example/site", "archive": "sample", "sha256": "%s"}],
          "retained": []
        }
        """.formatted(jar, digest(expected(PAYLOAD)));
  }

  static byte[] expected(String text) {
    int utf8 = 2048;
    return expected(ENTRY, text.getBytes(StandardCharsets.UTF_8), utf8);
  }

  /// Writes the independently specified single-entry ZIP envelope without the production writer.
  static byte[] expected(String entry, byte[] value, int flags) {
    byte[] name = entry.getBytes(StandardCharsets.UTF_8);
    var crc = new CRC32();
    crc.update(value);
    var bytes = new ByteArrayOutputStream();
    var out = new DataOutputStream(bytes);

    try {
      integer(out, 0x04034b50);
      shorts(out, 20, flags, 0, 0, 33);
      integer(out, (int) crc.getValue());
      integer(out, value.length);
      integer(out, value.length);
      shorts(out, name.length, 0);
      out.write(name);
      out.write(value);
      int central = bytes.size();

      integer(out, 0x02014b50);
      shorts(out, 20, 20, flags, 0, 0, 33);
      integer(out, (int) crc.getValue());
      integer(out, value.length);
      integer(out, value.length);
      shorts(out, name.length, 0, 0, 0, 0);
      integer(out, 0);
      integer(out, 0);
      out.write(name);
      int centralSize = bytes.size() - central;

      integer(out, 0x06054b50);
      shorts(out, 0, 0, 1, 1);
      integer(out, centralSize);
      integer(out, central);
      shorts(out, 0);
      return bytes.toByteArray();
    } catch (IOException failure) {
      throw new AssertionError("in-memory ZIP serialization failed", failure);
    }
  }

  private static void shorts(DataOutputStream output, int... values) throws IOException {
    for (int value : values) {
      output.writeShort(Short.reverseBytes((short) value));
    }
  }

  private static void integer(DataOutputStream output, int value) throws IOException {
    output.writeInt(Integer.reverseBytes(value));
  }

  static String digest(byte[] bytes) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (NoSuchAlgorithmException failure) {
      throw new AssertionError(failure);
    }
  }
}
