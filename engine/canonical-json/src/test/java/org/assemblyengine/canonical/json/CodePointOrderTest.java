package org.assemblyengine.canonical.json;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

/// Pins the code point order: ascending by code point, the order of the UTF-8 bytes, and not the
/// UTF-16 order of `String.compareTo`.
class CodePointOrderTest {
  private static final int PAIRS = 5000;
  private static final long SEED = 14;
  private static final int FF61 = 0xFF61;
  private static final int GRINNING_FACE = 0x1F600;

  @Test
  void aCodePointAboveFFFFComesAfterOneFromE000ToFFFF() {
    String halfwidthIdeographicFullStop = Character.toString(FF61);
    String grinningFace = Character.toString(GRINNING_FACE);

    int byCodePoint = CodePointOrder.INSTANCE.compare(halfwidthIdeographicFullStop, grinningFace);
    int byCodeUnit = halfwidthIdeographicFullStop.compareTo(grinningFace);

    assertTrue(byCodePoint < 0);
    // This is the disagreement the comparator exists for.
    assertTrue(byCodeUnit > 0);
  }

  @Test
  void aKeyComesBeforeLongerKeysItPrefixes() {
    assertTrue(CodePointOrder.INSTANCE.compare("", "a") < 0);
    assertTrue(CodePointOrder.INSTANCE.compare("ab", "abc") < 0);
    assertTrue(CodePointOrder.INSTANCE.compare("abc", "ab") > 0);
  }

  @Test
  void keysAreOrderedBeforeEscaping() {
    String lineFeed = Character.toString('\n');

    assertTrue(CodePointOrder.INSTANCE.compare(lineFeed, "A") < 0);
    assertTrue(CodePointOrder.INSTANCE.compare("A", "a") < 0);
  }

  @Test
  void equalStringsCompareEqual() {
    assertEquals(0, CodePointOrder.INSTANCE.compare("", ""));
    assertEquals(0, CodePointOrder.INSTANCE.compare("é", "é"));
  }

  @Test
  void aPrecomposedLetterAndItsDecompositionAreDifferentKeys() {
    String precomposed = "é";
    String decomposed = "é";

    assertTrue(CodePointOrder.INSTANCE.compare(precomposed, decomposed) != 0);
  }

  // Property: for strings without a surrogate, comparing by code point has the sign of comparing
  // their UTF-8 bytes as unsigned numbers, which the contract states as the key order.
  @Test
  void matchesTheUnsignedOrderOfUtf8BytesAndIsAntisymmetric() {
    var generator = new ValueGenerator(SEED);

    for (int i = 0; i < PAIRS; i++) {
      String a = generator.text();
      String b = generator.text();

      int byCodePoint = Integer.signum(CodePointOrder.INSTANCE.compare(a, b));
      int byBytes =
          Integer.signum(
              Arrays.compareUnsigned(
                  a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8)));
      int reversed = Integer.signum(CodePointOrder.INSTANCE.compare(b, a));

      assertEquals(byBytes, byCodePoint, "pair " + i + ": " + a + " and " + b);
      assertEquals(-byCodePoint, reversed, "pair " + i + " reversed");
    }
  }
}
