package org.assemblyengine.canonical.json;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/// Pins the fingerprints against digests known independently of this code.
class FingerprintTest {
  private static final String NULL_FINGERPRINT =
      "sha256:74234e98afe7498fb5daf1f36ac2d78acc339464f950703b8c019892f982b90b";
  // The SHA-256 of no bytes, from FIPS 180-4's own test vectors.
  private static final String EMPTY_FINGERPRINT =
      "sha256:e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";

  @Test
  void fingerprintsTheContractsNullExample() {
    assertEquals(NULL_FINGERPRINT, Fingerprint.of(JsonNull.NULL).text());
    assertEquals(NULL_FINGERPRINT, Fingerprint.of("null".getBytes(StandardCharsets.UTF_8)).text());
  }

  @Test
  void fingerprintsNoBytes() {
    assertEquals(EMPTY_FINGERPRINT, Fingerprint.of(new byte[0]).text());
  }

  @Test
  void aStreamsFingerprintIsTheFingerprintOfItsBytes() throws IOException {
    // Longer than the block `transferTo` reads, so the digest takes the bytes in several updates.
    byte[] bytes = new byte[100_000];
    for (int i = 0; i < bytes.length; i++) {
      bytes[i] = (byte) (i * 31 + 7);
    }

    Fingerprint streamed = Fingerprint.of(new ByteArrayInputStream(bytes));

    assertEquals(Fingerprint.of(bytes), streamed);
    assertEquals(EMPTY_FINGERPRINT, Fingerprint.of(InputStream.nullInputStream()).text());
    assertEquals(
        NULL_FINGERPRINT,
        Fingerprint.of(new ByteArrayInputStream("null".getBytes(StandardCharsets.UTF_8))).text());
  }

  @Test
  void aValuesFingerprintIsTheFingerprintOfItsCanonicalBytes() {
    var value = new JsonArray(List.of(new JsonInteger(1), new JsonString("a")));

    assertEquals(Fingerprint.of(CanonicalJson.write(value)), Fingerprint.of(value));
  }

  @Test
  void readsAFingerprintItWrote() {
    Fingerprint fingerprint = Fingerprint.of(JsonNull.NULL);

    assertEquals(Optional.of(fingerprint), Fingerprint.parse(fingerprint.text()));
    assertEquals(NULL_FINGERPRINT, fingerprint.toString());
  }

  @Test
  void givesTheDigitsWithoutThePrefix() {
    assertEquals(
        NULL_FINGERPRINT.substring("sha256:".length()), Fingerprint.of(JsonNull.NULL).digits());
  }

  @Test
  void refusesTextThatIsNotExactlyTheForm() {
    String digits = NULL_FINGERPRINT.substring("sha256:".length());
    String arabicIndicZero = "٠";

    assertEquals(Optional.empty(), Fingerprint.parse(digits));
    assertEquals(Optional.empty(), Fingerprint.parse(NULL_FINGERPRINT + "\n"));
    assertEquals(Optional.empty(), Fingerprint.parse(" " + NULL_FINGERPRINT));
    assertEquals(Optional.empty(), Fingerprint.parse(NULL_FINGERPRINT.toUpperCase(Locale.ROOT)));

    assertEquals(
        Optional.empty(),
        Fingerprint.parse(NULL_FINGERPRINT.substring(0, NULL_FINGERPRINT.length() - 1)));
    assertEquals(Optional.empty(), Fingerprint.parse(NULL_FINGERPRINT + "0"));
    assertEquals(
        Optional.empty(), Fingerprint.parse("sha256:" + arabicIndicZero + digits.substring(1)));

    assertEquals(Optional.empty(), Fingerprint.parse(""));
    assertThrows(IllegalArgumentException.class, () -> new Fingerprint(digits));

    assertTrue(Fingerprint.parse(EMPTY_FINGERPRINT).isPresent());
  }
}
