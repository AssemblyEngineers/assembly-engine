package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/// Pins when `ae` says that a newer version is out, and above all when it stays silent.
class UpdateNoticeTest {
  private static final LocalDate DAY = LocalDate.of(2027, 1, 1);
  private static final ReleaseNumber RUNNING = new ReleaseNumber(0, 6, 1);
  private static final InstalledCopy COPY =
      new InstalledCopy.FromScript(
          Path.of("/versions/ae-0.6.1"), Path.of("/versions"), Path.of("/bin/ae"));

  @TempDir Path temporary;

  private final AtomicInteger requests = new AtomicInteger();
  private HttpServer server;
  private UpdateNotice notice;
  private String newest = "0.7.0";

  @BeforeEach
  void serve() throws IOException {
    notice =
        new UpdateNotice(
            new UserFolders(temporary.resolve("settings/deep"), temporary.resolve("cache/deep")));
    server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    server.createContext(
        "/",
        exchange -> {
          requests.incrementAndGet();
          byte[] file =
              ("{\"format\":\"releases-1\",\"releases\":{\"ae\":\"" + newest + "\"}}")
                  .getBytes(StandardCharsets.UTF_8);
          exchange.sendResponseHeaders(200, file.length);
          exchange.getResponseBody().write(file);
          exchange.close();
        });
    server.start();
  }

  @AfterEach
  void stop() {
    server.stop(0);
  }

  @Test
  void aNewerVersionIsSaidOnceADay() {
    String expected =
        "ae 0.7.0 is out. Run `ae update` to install it, or `ae update --notice off` to hide"
            + " this.\n";

    assertEquals(Optional.of(expected), line(DAY));
    assertEquals(Optional.empty(), line(DAY));
    assertEquals(1, requests.get());
    assertEquals(Optional.of(expected), line(DAY.plusDays(1)));
  }

  @Test
  void aCopyOfHomebrewIsPointedToHomebrew() {
    assertEquals(
        Optional.of(
            "ae 0.7.0 is out. Run `brew upgrade ae` to install it, or `ae update --notice off` to"
                + " hide this.\n"),
        line(new InstalledCopy.FromHomebrew(), DAY));
  }

  @Test
  void aCopyOfSomeoneElseIsSilentAndLeavesNoFile() {
    assertEquals(Optional.empty(), line(new InstalledCopy.Other(), DAY));
    assertEquals(0, requests.get());
    assertFalse(Files.exists(check()));
  }

  @Test
  void nothingNewerIsSilentForTheRestOfTheDay() {
    newest = "0.6.1";
    assertEquals(Optional.empty(), line(DAY));
    newest = "0.7.0";
    assertEquals(Optional.empty(), line(DAY));
    assertEquals(1, requests.get());
  }

  @Test
  void aHostThatDoesNotAnswerCostsOneTryADay() {
    server.stop(0);

    assertEquals(Optional.empty(), line(DAY));
    assertTrue(Files.exists(check()));
  }

  @Test
  void theSettingTurnsItOffAndOn() throws Exception {
    notice.turn(UpdateNotice.Setting.OFF);
    assertEquals(Optional.empty(), line(DAY));
    assertEquals(0, requests.get());
    assertFalse(Files.exists(check()));

    notice.turn(UpdateNotice.Setting.ON);
    assertTrue(line(DAY).isPresent());
  }

  @Test
  void aSettingsFileThatCannotBeReadTurnsItOff() throws Exception {
    notice.turn(UpdateNotice.Setting.ON);
    for (String broken :
        List.of(
            "",
            "{\"updateNotice\":true}",
            "{\"format\":\"engine-settings-2\",\"updateNotice\":true}",
            "{\"format\":\"engine-settings-1\",\"updateNotice\":\"true\"}")) {
      Files.writeString(settings(), broken);
      assertEquals(Optional.empty(), line(DAY), broken);
    }
    assertEquals(0, requests.get());

    Files.writeString(settings(), "{\"format\": \"engine-settings-1\", \"updateNotice\": true}");
    assertTrue(line(DAY).isPresent());
  }

  @Test
  void aSettingsLinkThatLeadsNowhereTurnsItOff() throws IOException {
    Files.createDirectories(settings().getParent());
    Files.createSymbolicLink(settings(), temporary.resolve("not mounted"));

    assertEquals(Optional.empty(), line(DAY));
    assertEquals(0, requests.get());
  }

  @Test
  void aCheckFileThatCannotBeReadCountsAsMissing() throws IOException {
    Files.createDirectories(check().getParent());
    Files.writeString(check(), "{\"day\":\"2027-01-01\"}");

    assertTrue(line(DAY).isPresent());
    assertEquals(
        "{\"day\":\"2027-01-01\",\"format\":\"update-check-1\"}", Files.readString(check()));
  }

  @Test
  void aDayThatCannotBeRecordedMakesNoRequest() throws IOException {
    Files.writeString(temporary.resolve("cache"), "a file where the folder should be");

    assertEquals(Optional.empty(), line(DAY));
    assertEquals(0, requests.get());
  }

  @Test
  void onlyAPersonAtATerminalAfterACommandThatWorkedGetsIt() {
    var plan = List.of("--short", "plan");
    for (var watched :
        List.of(
            new UpdateNotice.Finished(plan, 0, true, Map.of()),
            new UpdateNotice.Finished(plan, 0, true, Map.of("CI", "")))) {
      assertTrue(watched.takesNotice(), watched.toString());
    }
    for (var silent :
        List.of(
            new UpdateNotice.Finished(plan, 0, false, Map.of()),
            new UpdateNotice.Finished(plan, 1, true, Map.of()),
            new UpdateNotice.Finished(plan, 0, true, Map.of("CI", "true")),
            new UpdateNotice.Finished(List.of("--json", "plan"), 0, true, Map.of()),
            new UpdateNotice.Finished(List.of("world", "inspect", "--json"), 0, true, Map.of()),
            new UpdateNotice.Finished(List.of("update", "--notice", "on"), 0, true, Map.of()))) {
      assertFalse(silent.takesNotice(), silent.toString());
    }
  }

  @Test
  @DisabledOnOs(
      value = OS.WINDOWS,
      disabledReason = "The home folders of macOS and Linux are no absolute paths on Windows.")
  void theFoldersAreTheOnesOfTheSystem() {
    Path home = temporary.resolve("home/sam");
    Path cache = temporary.resolve("cache");
    assertEquals(
        Optional.of(
            new UserFolders(
                home.resolve("Library/Application Support/Assembly Engine"),
                home.resolve("Library/Caches/Assembly Engine"))),
        UserFolders.of("Mac OS X", home.toString(), Map.of("XDG_CACHE_HOME", cache.toString())));
    assertEquals(
        Optional.of(
            new UserFolders(
                home.resolve(".config/assembly-engine"), cache.resolve("assembly-engine"))),
        UserFolders.of(
            "Linux",
            home.toString(),
            Map.of("XDG_CACHE_HOME", cache.toString(), "XDG_CONFIG_HOME", "relative")));
    assertEquals(Optional.empty(), UserFolders.of("Linux", "", Map.of()));
  }

  @Test
  void aNameThatCannotBeAPathGivesNoFolders() {
    String name = "/home/\0";
    assertEquals(Optional.empty(), UserFolders.of("Mac OS X", name, Map.of()));
    assertEquals(Optional.empty(), UserFolders.of("Linux", name, Map.of()));
    assertEquals(
        Optional.empty(), UserFolders.of("Linux", "/home/sam", Map.of("XDG_CACHE_HOME", name)));
  }

  private Path settings() {
    return temporary.resolve("settings/deep/settings.json");
  }

  private Path check() {
    return temporary.resolve("cache/deep/update-check.json");
  }

  private Optional<String> line(LocalDate day) {
    return line(COPY, day);
  }

  private Optional<String> line(InstalledCopy copy, LocalDate day) {
    String address = "http://127.0.0.1:" + server.getAddress().getPort() + "/releases.json";
    ReleasesFile releases = ReleasesFile.in(Map.of(ReleasesFile.VARIABLE, address)).orElseThrow();
    return notice.line(copy, RUNNING, releases, day);
  }
}
