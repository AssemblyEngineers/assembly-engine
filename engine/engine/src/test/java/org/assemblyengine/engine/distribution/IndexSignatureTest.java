package org.assemblyengine.engine.distribution;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/// Pins the signature file of an index and the check of it: the exact form of the file, and a
/// verification under any key of a list and under no other. The index, its signature and the key
/// are those of the fixtures, which a key made for them signed.
class IndexSignatureTest {
  private static final Path SERVED =
      Path.of(System.getProperty("assembly.fixtureRoot"), "distribution", "base", "served");
  private static final String KEY =
      "22bccda9edaceceb31ec129864641c37a4497970c48847791a66823bc72c3059";
  private static final String OTHER_KEY =
      "0000000000000000000000000000000000000000000000000000000000000001";

  private static byte[] file(String name) throws IOException {
    return Files.readAllBytes(SERVED.resolve(name));
  }

  private static byte[] signature() throws IOException {
    return IndexSignature.read(file("index.json.sig")).orElseThrow();
  }

  @Test
  void aSignatureFileIs128LowercaseDigitsAndALineFeedAndSpellsSixtyFourBytes() throws IOException {
    byte[] raw = signature();

    assertEquals(64, raw.length);
    assertArrayEquals(
        HexFormat.of()
            .parseHex(new String(file("index.json.sig"), StandardCharsets.US_ASCII).strip()),
        raw);
  }

  // Each of these is a file that spells a signature and is not in the form.
  @Test
  void aFileThatIsNotExactlyInTheFormIsRefused() throws IOException {
    String digits = new String(file("index.json.sig"), StandardCharsets.US_ASCII).strip();
    List<String> refused =
        List.of(
            digits,
            digits + "\n\n",
            digits + "\r\n",
            digits.toUpperCase(Locale.ROOT) + "\n",
            digits.substring(1) + "\n",
            digits + "0\n",
            "\n" + digits,
            "");

    for (String text : refused) {
      assertEquals(
          Optional.empty(), IndexSignature.read(text.getBytes(StandardCharsets.US_ASCII)), text);
    }
  }

  @Test
  void aKeyOfTheListThatSignedTheBytesServedVerifiesThem() throws IOException {
    assertTrue(IndexSignature.verifies(file("index.json"), signature(), List.of(KEY)));
  }

  // The key that signed is the last one of the list, and the first one signed nothing.
  @Test
  void anyKeyOfTheListMayBeTheOneThatSigned() throws IOException {
    assertTrue(IndexSignature.verifies(file("index.json"), signature(), List.of(OTHER_KEY, KEY)));
    assertTrue(IndexSignature.verifies(file("index.json"), signature(), List.of(KEY, OTHER_KEY)));
  }

  @Test
  void noKeyOutsideTheListVerifies() throws IOException {
    assertFalse(IndexSignature.verifies(file("index.json"), signature(), List.of(OTHER_KEY)));
    assertFalse(IndexSignature.verifies(file("index.json"), signature(), List.of()));
  }

  // One changed byte of the index is a different message.
  @Test
  void aChangedIndexIsNotVerified() throws IOException {
    byte[] changed = file("index.json");
    changed[changed.length - 1] ^= 1;

    assertFalse(IndexSignature.verifies(changed, signature(), List.of(KEY)));
  }

  @Test
  void aSignatureOfTheWrongBytesIsNotVerified() throws IOException {
    byte[] raw = signature();
    raw[0] ^= 1;

    assertFalse(IndexSignature.verifies(file("index.json"), raw, List.of(KEY)));
  }
}
