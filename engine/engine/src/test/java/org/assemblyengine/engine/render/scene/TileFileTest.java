package org.assemblyengine.engine.render.scene;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.OptionalInt;
import org.junit.jupiter.api.Test;

/// Pins how the count of quads is read back from the start of a tile file: only from a start that
/// holds the members a tile file begins with, in their order and of their forms, through its
/// `layer`, and only up to the most quads a tile holds. The longest such start fits in the bytes
/// the request reads.
class TileFileTest {
  private static final String DIGITS = "0123456789abcdef".repeat(4);
  private static final String FINGERPRINT = "\"sha256:" + DIGITS + "\"";

  private static OptionalInt count(String start) {
    return TileFile.count(start.getBytes(StandardCharsets.UTF_8));
  }

  private static String start(String assets, String count, String detail, String layer) {
    return "{\"assets\":"
        + assets
        + ",\"count\":"
        + count
        + ",\"detail\":"
        + detail
        + ",\"layer\":\""
        + layer
        + "\",\"quads\":{";
  }

  @Test
  void theCountIsReadAfterAnArchiveFingerprintOrNullAndBeforeTheDetailAndTheLayer() {
    assertEquals(OptionalInt.of(0), count(start("null", "0", "0", "world")));
    assertEquals(OptionalInt.of(1_048_576), count(start(FINGERPRINT, "1048576", "1", "design")));
  }

  @Test
  void theLongestStartATileHasFitsTheBytesARequestReads() {
    String longest = start(FINGERPRINT, "1048576", "1", "design");
    byte[] read = longest.substring(0, TileFile.START).getBytes(StandardCharsets.UTF_8);

    assertEquals(OptionalInt.of(1_048_576), TileFile.count(read));
  }

  @Test
  void aCountPastTheMostQuadsATileHoldsIsNoCount() {
    assertEquals(OptionalInt.empty(), count(start("null", "1048577", "0", "world")));
    assertEquals(OptionalInt.empty(), count(start("null", "99999999", "0", "world")));
  }

  @Test
  void aStartThatIsNotATilesIsNoCount() {
    List<String> starts =
        List.of(
            "",
            "{}",
            "{\"assets\":null,\"count\":5",
            start("null", "05", "0", "world"),
            start("null", "-1", "0", "world"),
            start("\"sha256:XYZ\"", "5", "0", "world"),
            start("\"sha256:" + DIGITS.substring(1) + "\"", "5", "0", "world"),
            start("\"sha256:" + DIGITS + "0\"", "5", "0", "world"),
            start("null", "5", "2", "world"),
            start("null", "5", "0", "plan"),
            "{\"assets\":null,\"count\":5,\"layer\":\"world\",\"detail\":0,",
            "{\"count\":5,\"assets\":null,\"detail\":0,\"layer\":\"world\"",
            " " + start("null", "5", "0", "world"));

    for (String start : starts) {
      assertEquals(OptionalInt.empty(), count(start), start);
    }
  }
}
