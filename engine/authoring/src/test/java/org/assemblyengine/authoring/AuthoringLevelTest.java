package org.assemblyengine.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/// Pins the authoring API's level and packages to their sources: the level to the contract and the
/// packages to what the two API modules export.
class AuthoringLevelTest {
  private static final Path API_LEVEL = Path.of("src", "test", "resources", "authoring-level.txt");
  private static final Pattern EXPORTS =
      Pattern.compile("^\\s*exports\\s+([A-Za-z0-9_.]+)\\s*;", Pattern.MULTILINE);

  @Test
  void theLevelIsTheContracts() throws IOException {
    Matcher level =
        Pattern.compile("(\\d+)\\.(\\d+)\\.(\\d+)")
            .matcher(Files.readString(API_LEVEL, StandardCharsets.UTF_8).strip());

    assertTrue(level.matches(), "the expected authoring API level has three parts");
    assertEquals(
        List.of(level.group(1), level.group(2), level.group(3)),
        List.of(
            String.valueOf(AuthoringLevel.MAJOR),
            String.valueOf(AuthoringLevel.MINOR),
            String.valueOf(AuthoringLevel.PATCH)));
  }

  @Test
  void aPartBuiltAgainstTheSameMajorAndMinorAndNoLaterPatchIsAccepted() {
    assertTrue(AuthoringLevel.accepts("0.2.0"));
    assertTrue(AuthoringLevel.accepts("0.2.1"));
    assertTrue(AuthoringLevel.accepts("0.2.2"));
    assertTrue(AuthoringLevel.accepts("0.2.3"));
    assertTrue(AuthoringLevel.accepts("0.2.4"));
    assertTrue(AuthoringLevel.accepts("0.2.5"));
    assertTrue(AuthoringLevel.accepts("0.2.6"));
    assertTrue(AuthoringLevel.accepts("0.2.7"));
    assertTrue(AuthoringLevel.accepts("0.2.8"));
    assertTrue(AuthoringLevel.accepts("0.2.9"));
    assertTrue(AuthoringLevel.accepts("0.2.10"));
    assertTrue(AuthoringLevel.accepts("0.2.11"));
    assertTrue(AuthoringLevel.accepts("0.2.12"));
    assertTrue(AuthoringLevel.accepts("0.2.13"));
    assertTrue(AuthoringLevel.accepts("0.2.14"));
    assertTrue(AuthoringLevel.accepts("0.2.15"));
    assertTrue(AuthoringLevel.accepts("0.2.16"));
    assertTrue(AuthoringLevel.accepts("0.2.17"));
    assertTrue(AuthoringLevel.accepts("0.2.18"));
    assertTrue(AuthoringLevel.accepts("0.2.19"));
    assertTrue(AuthoringLevel.accepts("0.2.20"));
    assertTrue(AuthoringLevel.accepts("0.2.21"));
    assertTrue(AuthoringLevel.accepts("0.2.22"));
    assertTrue(AuthoringLevel.accepts("0.2.23"));
    assertFalse(AuthoringLevel.accepts("0.2.24"), "a later patch");
    assertFalse(AuthoringLevel.accepts("0.1.6"), "the incompatible solve API");
    assertFalse(AuthoringLevel.accepts("0.3.0"), "another minor");
    assertFalse(AuthoringLevel.accepts("1.1.0"), "another major");
    assertThrows(IllegalArgumentException.class, () -> AuthoringLevel.accepts("0.1"));
  }

  @Test
  void aRefusalNamesTheLevelThePartNeedsAndTheLevelsThisOneLoads() {
    String minor = AuthoringLevel.MAJOR + "." + AuthoringLevel.MINOR + ".";

    assertEquals(
        Optional.of(
            "It needs authoring API 0.3.0, and this ae loads "
                + minor
                + "0 to "
                + minor
                + AuthoringLevel.PATCH
                + "."),
        AuthoringLevel.refusal("0.3.0"));
    assertEquals(Optional.empty(), AuthoringLevel.refusal(minor + "0"));
  }

  @Test
  void theApiPackagesAreWhatTheApiModulesExport() throws IOException {
    assertEquals(exports("extension-api"), ApiPackages.EXTENSION);
    assertEquals(exports("authoring-api"), ApiPackages.AUTHORING);
  }

  @Test
  void aPackageOfEitherApiIsOneAndItsSubpackagesAreNot() {
    assertTrue(ApiPackages.contains("org.assemblyengine.extension.api.space"));
    assertTrue(ApiPackages.contains("org.assemblyengine.authoring.api"));
    assertFalse(ApiPackages.contains("org.assemblyengine.authoring.api.inner"));
    assertFalse(ApiPackages.contains("org.assemblyengine.authoring"));
    assertEquals("", ApiPackages.packageOf("Unnamed"));
    assertEquals("a.b", ApiPackages.packageOf("a.b.C"));
  }

  private static List<String> exports(String module) throws IOException {
    Matcher exports =
        EXPORTS.matcher(
            Files.readString(
                Path.of("..", module, "src", "main", "java", "module-info.java"),
                StandardCharsets.UTF_8));
    var exported = new ArrayList<String>();
    while (exports.find()) {
      exported.add(exports.group(1));
    }
    return exported;
  }
}
