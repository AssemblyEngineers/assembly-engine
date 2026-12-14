package org.assemblyengine.canonical.json;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/// Runs every case under `engine/conformance/fixtures/canonical-json` against this module's reader,
/// writer and fingerprints. The cases are found by listing the directories, so a new case runs
/// without a change here, and a kind with no cases fails. The `conformance` task declares the
/// fixture tree as an input, so a fixture-only change reruns this class.
class CanonicalJsonConformanceTest {
  private static final Path FIXTURES = Path.of("..", "conformance", "fixtures", "canonical-json");
  private static final String FINGERPRINT = "fingerprint.txt";

  @TestFactory
  Stream<DynamicTest> valueCases() throws IOException {
    return cases("values")
        .map(directory ->
            dynamicTest(
                directory.getFileName().toString(),
                () -> {
                  byte[] canonical = bytes(directory, "canonical");

                  // Reading gives a value, and writing that value gives the bytes again.
                  var accepted =
                      assertInstanceOf(ReadResult.Accepted.class, CanonicalJson.read(canonical));
                  assertArrayEquals(canonical, CanonicalJson.write(accepted.value()));

                  // The fingerprint of the bytes is the one recorded, and a reader accepts it.
                  String recorded =
                      Files.readString(directory.resolve(FINGERPRINT), StandardCharsets.UTF_8);
                  assertEquals(recorded, Fingerprint.of(canonical).text());
                  assertEquals(recorded, Fingerprint.of(accepted.value()).text());
                  assertEquals(Optional.of(new Fingerprint(recorded)), Fingerprint.parse(recorded));
                }));
  }

  @TestFactory
  Stream<DynamicTest> refusals() throws IOException {
    return cases("refuse")
        .map(directory ->
            dynamicTest(
                directory.getFileName().toString(),
                () ->
                    assertInstanceOf(
                        ReadResult.Refused.class, CanonicalJson.read(bytes(directory, "input")))));
  }

  // The token reader meets the same contract as the reader: it reads
  // the value of each canonical case, and it refuses each refusal case, if only at its end.
  @TestFactory
  Stream<DynamicTest> tokenReaderReadsTheValueOfEveryValueCase() throws IOException {
    return cases("values")
        .map(directory ->
            dynamicTest(
                directory.getFileName().toString(),
                () -> {
                  byte[] canonical = bytes(directory, "canonical");

                  var read =
                      assertInstanceOf(ReadResult.Accepted.class, CanonicalJson.read(canonical));

                  assertEquals(Optional.of(read.value()), streamed(canonical));
                }));
  }

  @TestFactory
  Stream<DynamicTest> tokenReaderRefusesEveryRefusalCase() throws IOException {
    return cases("refuse")
        .map(directory ->
            dynamicTest(
                directory.getFileName().toString(),
                () -> assertEquals(Optional.empty(), streamed(bytes(directory, "input")))));
  }

  // The value the token reader reads from the bytes, or empty when it refuses them anywhere.
  private static Optional<JsonValue> streamed(byte[] bytes) {
    try {
      CanonicalStream stream = CanonicalJson.stream(bytes);
      stream.next();
      JsonValue value = stream.value();
      return stream.next() == CanonicalStream.Token.END ? Optional.of(value) : Optional.empty();
    } catch (CanonicalStream.NotCanonical e) {
      return Optional.empty();
    }
  }

  @TestFactory
  Stream<DynamicTest> fingerprintRefusals() throws IOException {
    return cases("refuse-fingerprint")
        .map(directory ->
            dynamicTest(
                directory.getFileName().toString(),
                () -> {
                  String text =
                      Files.readString(directory.resolve(FINGERPRINT), StandardCharsets.UTF_8);
                  assertEquals(Optional.empty(), Fingerprint.parse(text));
                }));
  }

  // The case directories of one kind in name order. A kind with none is a failure: a run that
  // checked nothing would pass by default.
  private static Stream<Path> cases(String kind) throws IOException {
    Path directory = FIXTURES.resolve(kind);
    assertTrue(Files.isDirectory(directory), directory + " is not a directory");

    List<Path> cases;
    try (Stream<Path> listed = Files.list(directory)) {
      cases = listed.filter(Files::isDirectory).sorted().toList();
    }

    assertFalse(cases.isEmpty(), "there are no " + kind + " cases under " + FIXTURES);
    return cases.stream();
  }

  // A file is the bytes themselves as `.json`, or pairs of hexadecimal digits as `.hex`.
  private static byte[] bytes(Path directory, String name) throws IOException {
    Path json = directory.resolve(name + ".json");
    if (Files.isRegularFile(json)) {
      return Files.readAllBytes(json);
    }
    String hex = Files.readString(directory.resolve(name + ".hex"), StandardCharsets.UTF_8);
    return HexFormat.of().parseHex(hex.replace(" ", "").replace("\n", ""));
  }
}
