package org.assemblyengine.engine.distribution;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.registry.ComponentVersion;
import org.junit.jupiter.api.Test;

/// Pins the component index as a reader accepts it: a JSON value of format 1 that lists components
/// by id, each with at least one version, and for each version a jar with a fingerprint and a
/// length from 22 to 134,217,728. Each refusal is a variant of an index that is otherwise valid, so
/// one test fails exactly when its rule stops holding.
class ComponentIndexTest {
  private static final String FINGERPRINT = "sha256:" + "a".repeat(64);

  private static String jar(String fingerprint, String size) {
    return "{\"fingerprint\": \"" + fingerprint + "\", \"size\": " + size + "}";
  }

  private static String index(String components) {
    return "{\"format\": 1, \"components\": " + components + "}";
  }

  private static String one(String id, String version, String jar) {
    return "{\"" + id + "\": {\"" + version + "\": " + jar + "}}";
  }

  private static Reading<ComponentIndex> read(String text) {
    return ComponentIndex.read(text.getBytes(StandardCharsets.UTF_8));
  }

  private static void assertInvalidMembers(String text) {
    var refused = assertInstanceOf(Reading.Refused.class, read(text), text);
    assertEquals(Cause.INVALID_MEMBERS, refused.refusal().cause(), text);
  }

  private static void assertAccepted(String text) {
    assertInstanceOf(Reading.Accepted.class, read(text), text);
  }

  @Test
  void aValidIndexListsEachVersionWithItsJarAndOrdersThemAsNumbers() {
    var accepted =
        (Reading.Accepted<ComponentIndex>)
            read(
                index(
                    "{\"example.b\": {\"1.9.0\": "
                        + jar(FINGERPRINT, "100")
                        + ", \"1.10.0\": "
                        + jar(FINGERPRINT, "200")
                        + "}, \"example.a\": {\"0.0.1\": "
                        + jar(FINGERPRINT, "22")
                        + "}}"));

    var versions = accepted.value().versions("example.b").orElseThrow();
    assertEquals(new ComponentVersion(1, 10, 0), versions.lastKey());
    assertEquals(
        new ComponentIndex.Listed(new Fingerprint(FINGERPRINT), 200),
        versions.lastEntry().getValue());
    assertEquals(100, versions.firstEntry().getValue().size());
    assertTrue(accepted.value().versions("example.c").isEmpty());
  }

  @Test
  void textThatIsNoJsonValueIsRefusedAsNotAValue() {
    for (String text :
        List.of(
            "not json",
            "",
            "{\"format\": 1, \"format\": 1, \"components\": {}}",
            index(one("example.a", "1.0.0", jar(FINGERPRINT, "22.5"))))) {
      var refused = assertInstanceOf(Reading.Refused.class, read(text), text);
      assertEquals(Cause.NOT_A_VALUE, refused.refusal().cause(), text);
    }
  }

  @Test
  void anIndexWithNoComponentsIsValid() {
    assertAccepted(index("{}"));
  }

  @Test
  void anIndexMustBeAnObjectOfFormat1WithExactlyTheTwoMembers() {
    assertInvalidMembers("[]");
    assertInvalidMembers("{\"components\": {}}");
    assertInvalidMembers("{\"format\": 1}");
    assertInvalidMembers("{\"format\": 2, \"components\": {}}");
    assertInvalidMembers("{\"format\": \"1\", \"components\": {}}");
    assertInvalidMembers("{\"format\": 1, \"components\": {}, \"other\": 1}");
    assertInvalidMembers(index("[]"));
  }

  @Test
  void aComponentIsListedUnderAnIdOfLowercaseNamesJoinedByDots() {
    assertAccepted(index(one("example.transport_2", "1.0.0", jar(FINGERPRINT, "22"))));
    for (String id : List.of("Example", "example.", ".example", "1example", "a-b", "a..b", "")) {
      assertInvalidMembers(index(one(id, "1.0.0", jar(FINGERPRINT, "22"))));
    }
  }

  @Test
  void aComponentListsAtLeastOneVersion() {
    assertInvalidMembers(index("{\"example.a\": {}}"));
    assertInvalidMembers(index("{\"example.a\": []}"));
  }

  @Test
  void aVersionIsThreeDecimalNumbersWithNoLeadingZeroAndAtMostNineDigits() {
    assertAccepted(index(one("example.a", "999999999.0.10", jar(FINGERPRINT, "22"))));
    for (String version :
        List.of("1.0", "01.0.0", "1.00.0", "1.0.00", "1000000000.0.0", "1.0.0-rc", "v1.0.0", "")) {
      assertInvalidMembers(index(one("example.a", version, jar(FINGERPRINT, "22"))));
    }
  }

  @Test
  void aJarHasExactlyAFingerprintAndASize() {
    assertInvalidMembers(
        index("{\"example.a\": {\"1.0.0\": {\"fingerprint\": \"" + FINGERPRINT + "\"}}}"));
    assertInvalidMembers(index("{\"example.a\": {\"1.0.0\": {\"size\": 22}}}"));
    assertInvalidMembers(
        index(
            "{\"example.a\": {\"1.0.0\": {\"fingerprint\": \""
                + FINGERPRINT
                + "\", \"size\": 22, \"other\": 1}}}"));
    assertInvalidMembers(index("{\"example.a\": {\"1.0.0\": \"jar\"}}"));
  }

  @Test
  void aFingerprintIsSha256AndSixtyFourLowercaseDigits() {
    for (String fingerprint :
        List.of(
            "sha256:" + "A".repeat(64),
            "sha256:" + "a".repeat(63),
            "sha256:" + "a".repeat(65),
            "sha1:" + "a".repeat(40),
            "a".repeat(64),
            "")) {
      assertInvalidMembers(index(one("example.a", "1.0.0", jar(fingerprint, "22"))));
    }
  }

  // 22 is the length of an empty zip file, and 134,217,728 twice the bound on the entries of a jar.
  @Test
  void aSizeIsAnIntegerFrom22To134217728() {
    assertAccepted(index(one("example.a", "1.0.0", jar(FINGERPRINT, "22"))));
    assertAccepted(index(one("example.a", "1.0.0", jar(FINGERPRINT, "134217728"))));
    for (String size : List.of("21", "0", "-22", "134217729", "\"22\"", "null")) {
      assertInvalidMembers(index(one("example.a", "1.0.0", jar(FINGERPRINT, size))));
    }
  }
}
