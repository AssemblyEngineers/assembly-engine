package org.assemblyengine.engine.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Optional;
import org.assemblyengine.engine.command.DigestPrefix;
import org.junit.jupiter.api.Test;

/// Pins what a command line may give to name a stored file: one to 64 lowercase hexadecimal digits,
/// with `sha256:` before them or without.
class DigestPrefixTest {
  private static final String FULL =
      "bda553f67f242b910b86c6b2b82363ecbf609b26942769601719cf945125a3a7";

  @Test
  void readsDigitsWithOrWithoutTheHashPrefix() {
    assertEquals(Optional.of(new DigestPrefix("a")), DigestPrefix.parse("a"));
    assertEquals(Optional.of(new DigestPrefix("0")), DigestPrefix.parse("sha256:0"));
    assertEquals(Optional.of(new DigestPrefix(FULL)), DigestPrefix.parse(FULL));
    assertEquals(Optional.of(new DigestPrefix(FULL)), DigestPrefix.parse("sha256:" + FULL));
  }

  @Test
  void refusesAnythingElse() {
    for (String text :
        new String[] {
          "",
          "sha256:",
          "A",
          "bdA5",
          "g",
          "bda 5",
          " bda5",
          "bda5\n",
          "../a",
          "a.json",
          "0x1",
          "sha256:sha256:ab",
          "SHA256:ab",
          FULL + "0"
        }) {
      assertEquals(Optional.empty(), DigestPrefix.parse(text), text);
    }
  }

  @Test
  void aValueOfAnotherFormIsAnEngineInvariantBreach() {
    assertThrows(IllegalArgumentException.class, () -> new DigestPrefix("sha256:ab"));
    assertThrows(IllegalArgumentException.class, () -> new DigestPrefix(""));
    assertThrows(IllegalArgumentException.class, () -> new DigestPrefix(FULL + "0"));
  }
}
