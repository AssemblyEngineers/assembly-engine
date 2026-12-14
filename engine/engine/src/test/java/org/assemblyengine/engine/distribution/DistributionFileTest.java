package org.assemblyengine.engine.distribution;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.reader.Reading;
import org.junit.jupiter.api.Test;

/// Pins the distribution file as a reader accepts it: one JSON value with an address of a directory
/// and a list of Ed25519 public keys, each different and none of small order, and nothing else.
/// Each refusal is a variant of a file that is otherwise valid, so one test fails exactly when its
/// rule stops holding.
class DistributionFileTest {
  private static final String KEY =
      "22bccda9edaceceb31ec129864641c37a4497970c48847791a66823bc72c3059";
  private static final String OTHER = "a".repeat(64);
  private static final String ADDRESS = "\"http://127.0.0.1:8080/\"";

  private static Reading<DistributionFile> read(String text) {
    return DistributionFile.read(text.getBytes(StandardCharsets.UTF_8), "distribution.json");
  }

  private static String file(String address, String keys) {
    return "{\"index\": " + address + ", \"keys\": " + keys + "}";
  }

  private static String keys(String... keys) {
    return "["
        + String.join(", ", java.util.Arrays.stream(keys).map(k -> "\"" + k + "\"").toList())
        + "]";
  }

  private static void assertInvalidMembers(String text) {
    var refused = assertInstanceOf(Reading.Refused.class, read(text), text);
    assertEquals(Cause.CONFIG_INVALID_MEMBERS, refused.refusal().cause(), text);
  }

  @Test
  void aValidFileGivesItsAddressAndKeysInTheOrderItListsThem() {
    var accepted = assertInstanceOf(Reading.Accepted.class, read(file(ADDRESS, keys(OTHER, KEY))));

    assertEquals(
        new DistributionFile("http://127.0.0.1:8080/", List.of(OTHER, KEY)), accepted.value());
  }

  @Test
  void anAddressMayHaveAPathAndUseHttps() {
    for (String address :
        List.of(
            "\"https://components.example/v1/\"", "\"http://host:1/a/b/c/\"", "\"http://h/\"")) {
      assertInstanceOf(Reading.Accepted.class, read(file(address, keys(KEY))), address);
    }
  }

  @Test
  void textThatIsNoJsonValueIsRefusedAsNotAValue() {
    for (String text :
        List.of(
            "not json", "", "{\"index\": \"http://h/\", \"index\": \"http://h/\", \"keys\": []}")) {
      var refused = assertInstanceOf(Reading.Refused.class, read(text), text);
      assertEquals(Cause.CONFIG_NOT_A_VALUE, refused.refusal().cause(), text);
    }
  }

  @Test
  void aValueThatIsNotAnObjectWithExactlyTheTwoMembersIsRefused() {
    assertInvalidMembers("[]");
    assertInvalidMembers("{\"keys\": " + keys(KEY) + "}");
    assertInvalidMembers("{\"index\": " + ADDRESS + "}");
    assertInvalidMembers("{\"index\": " + ADDRESS + ", \"keys\": " + keys(KEY) + ", \"other\": 1}");
  }

  @Test
  void anAddressMustBeAnHttpOrHttpsDirectoryEndingInASlash() {
    for (String address :
        List.of(
            "\"http://127.0.0.1:8080\"",
            "\"ftp://h/\"",
            "\"http://\"",
            "\"http:///\"",
            "\"http://h/?q=1/\"",
            "\"http://h/#f/\"",
            "\"http://h /\"",
            "\"h/\"",
            "1",
            "null")) {
      assertInvalidMembers(file(address, keys(KEY)));
    }
  }

  @Test
  void theKeysMustBeAListOfAtLeastOneKey() {
    assertInvalidMembers(file(ADDRESS, "[]"));
    assertInvalidMembers(file(ADDRESS, "\"" + KEY + "\""));
    assertInvalidMembers(file(ADDRESS, "[1]"));
  }

  @Test
  void aKeyMustBe64LowercaseHexadecimalDigits() {
    for (String key :
        List.of(
            KEY.toUpperCase(java.util.Locale.ROOT),
            KEY.substring(1),
            KEY + "0",
            "g" + KEY.substring(1),
            "")) {
      assertInvalidMembers(file(ADDRESS, keys(KEY, key)));
    }
  }

  // The same key twice is one trust root listed twice; the second place is the one refused.
  @Test
  void aKeyMayNotBeListedTwice() {
    assertInvalidMembers(file(ADDRESS, keys(KEY, KEY)));
    assertInvalidMembers(file(ADDRESS, keys(KEY, OTHER, KEY)));
  }

  @Test
  void aKeyThatIsAnEncodingOfAPointOfSmallOrderIsRefusedWhereverItIsListed() {
    assertEquals(8, DistributionFile.SMALL_ORDER.size());
    for (String key : DistributionFile.SMALL_ORDER) {
      assertInvalidMembers(file(ADDRESS, keys(key)));
      assertInvalidMembers(file(ADDRESS, keys(KEY, key)));
    }
  }

  // The all-zero key with its last digit changed is not one of the eight.
  @Test
  void aKeyNextToASmallOrderKeyIsNotRefusedForIt() {
    String nearby = "0".repeat(63) + "2";

    assertInstanceOf(Reading.Accepted.class, read(file(ADDRESS, keys(nearby))));
  }
}
