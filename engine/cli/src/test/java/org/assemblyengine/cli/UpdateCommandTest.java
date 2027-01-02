package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins which copies `ae update` replaces, when it asks, and what it gives the install script. The
/// package check runs the real script.
class UpdateCommandTest {
  private static final String RUNNING = "0.6.1";

  @TempDir Path temporary;

  private Path root;
  private Path folder;

  /// A copy as the install script leaves it, with a script that writes down what it was given.
  @BeforeEach
  void copy() throws IOException {
    root = temporary.toRealPath();
    folder = root.resolve("versions/ae-0.6.1");
    Files.createDirectories(folder.resolve("jdk"));
    Files.createDirectories(folder.resolve("libexec"));
    Files.createFile(folder.resolve("ae"));
    Files.createDirectories(root.resolve("bin"));
    Files.createSymbolicLink(link(), folder.resolve("ae"));
    Files.writeString(root.resolve("versions/command-link"), link() + "\n");
    script(0);
  }

  @Test
  void aNewerVersionIsInstalledAfterAYes() throws IOException {
    for (String answer : new String[] {"y\n", "yes\n", " Y \n", "YES"}) {
      Result result = run("0.7.0", true, answer);

      assertEquals(ExitCode.FINISHED, result.status(), answer);
      assertEquals(
          """
          ae 0.6.1 -> 0.7.0
          Release notes: https://github.com/AssemblyEngineers/assembly-engine/releases/tag/ae-0.7.0
          Install it? [y/N] \
          To go back to ae 0.6.1: ln -sf %s %s
          """
              .formatted(folder.resolve("ae"), link()),
          result.out());
      assertEquals(
          "0.7.0\n" + root.resolve("versions") + "\n" + root.resolve("bin") + "\n",
          Files.readString(installed()));
      Files.delete(installed());
    }
  }

  @Test
  void anyOtherAnswerInstallsNothing() throws IOException {
    for (String answer : new String[] {"", "\n", "n\n", "yep\n", "no\ny\n"}) {
      Result result = run("0.7.0", true, answer);

      assertEquals(ExitCode.FINISHED, result.status(), answer);
      assertTrue(result.out().endsWith("Install it? [y/N] Nothing was changed.\n"), result.out());
      assertFalse(Files.exists(installed()), answer);
    }
  }

  @Test
  void withoutATerminalItInstallsOnlyWithYes() throws IOException {
    assertRefused("Run `ae update --yes`.", run("0.7.0", false, "y\n"));

    var command = new UpdateCommand();
    command.yes = true;
    Result result = run(command, () -> InstalledCopy.of(folder.resolve("jdk")), "0.7.0", false, "");

    assertEquals(ExitCode.FINISHED, result.status());
    assertFalse(result.out().contains("Install it?"), result.out());
    assertTrue(Files.exists(installed()));
  }

  @Test
  void nothingNewerIsSaidAndInstallsNothing() throws IOException {
    for (String newest : new String[] {"0.6.1", "0.6.0"}) {
      Result result = run(newest, false, "");

      assertEquals(ExitCode.FINISHED, result.status());
      assertEquals("ae 0.6.1 is the newest version.\n", result.out());
      assertFalse(Files.exists(installed()));
    }
  }

  @Test
  void noAnswerIsRefused() throws IOException {
    assertRefused("Check the connection and try again.", run("nonsense", true, "y\n"));
  }

  @Test
  void aScriptThatFailsIsRefusedWithoutAWayBack() throws IOException {
    script(1);

    Result result = run("0.7.0", true, "y\n");

    assertRefused("The old version is still in use.", result);
    assertFalse(result.out().contains("To go back"), result.out());
  }

  @Test
  void aCopyOfHomebrewOrOfAnyoneElseIsRefusedBeforeAnyRequest() throws IOException {
    for (var copy :
        Map.of(
                "Run `brew upgrade ae`.",
                new InstalledCopy.FromHomebrew(),
                "Update it the way it was installed, or use the version that replaced it.",
                new InstalledCopy.Other())
            .entrySet()) {
      Result result = run(new UpdateCommand(), copy::getValue, "0.7.0", true, "y\n");

      assertRefused(copy.getKey(), result);
      assertEquals(0, result.requests());
    }
  }

  @Test
  void aCopyThatWasReplacedWhileTheQuestionStoodIsRefused() throws IOException {
    var copies =
        List.of(InstalledCopy.of(folder.resolve("jdk")), new InstalledCopy.Other()).iterator();

    Result result = run(new UpdateCommand(), copies::next, "0.7.0", true, "y\n");

    assertRefused(
        "Update it the way it was installed, or use the version that replaced it.", result);
    assertTrue(result.out().contains("Install it?"), result.out());
    assertFalse(Files.exists(installed()));
  }

  @Test
  void anyCopyTurnsTheNoticeOffAndOnWithoutARequest() throws IOException {
    for (var copy : List.of(new InstalledCopy.FromHomebrew(), new InstalledCopy.Other())) {
      for (var setting : List.of(UpdateNotice.Setting.OFF, UpdateNotice.Setting.ON)) {
        var command = new UpdateCommand();
        command.notice = setting;
        boolean on = setting == UpdateNotice.Setting.ON;

        Result result = run(command, () -> copy, "0.7.0", false, "");

        assertEquals(ExitCode.FINISHED, result.status());
        assertEquals(0, result.requests());
        assertEquals(
            "{\"format\":\"engine-settings-1\",\"updateNotice\":" + on + "}",
            Files.readString(root.resolve("settings/settings.json")));
      }
    }
  }

  @Test
  void theCopyInACellarIsOfHomebrew() throws IOException {
    Path cellar = root.resolve("Cellar/ae/0.6.1/libexec");
    Files.createDirectories(cellar.resolve("jdk"));
    Files.createFile(cellar.resolve("ae"));
    // Homebrew runs its packages through a link outside the cellar.
    Path opt = Files.createSymbolicLink(root.resolve("opt"), root.resolve("Cellar/ae/0.6.1"));

    assertInstanceOf(
        InstalledCopy.FromHomebrew.class, InstalledCopy.of(opt.resolve("libexec/jdk")));
  }

  @Test
  void aCopyTheRecordedLinkDoesNotLeadToIsOfSomeoneElse() throws IOException {
    Path jdk = folder.resolve("jdk");
    assertEquals(
        new InstalledCopy.FromScript(folder, root.resolve("versions"), link()),
        InstalledCopy.of(jdk));

    Path newer = Files.createDirectories(root.resolve("versions/ae-0.7.0"));
    Files.createFile(newer.resolve("ae"));
    Files.delete(link());
    assertInstanceOf(InstalledCopy.Other.class, InstalledCopy.of(jdk));
    Files.createSymbolicLink(link(), newer.resolve("ae"));
    assertInstanceOf(InstalledCopy.Other.class, InstalledCopy.of(jdk));
    Files.delete(link());
    Files.createFile(link());
    assertInstanceOf(InstalledCopy.Other.class, InstalledCopy.of(jdk));

    Files.delete(link());
    Files.createSymbolicLink(link(), folder.resolve("ae"));
    assertInstanceOf(InstalledCopy.FromScript.class, InstalledCopy.of(jdk));
    Files.writeString(root.resolve("versions/command-link"), "ae\n");
    assertInstanceOf(InstalledCopy.Other.class, InstalledCopy.of(jdk));
    Files.delete(root.resolve("versions/command-link"));
    assertInstanceOf(InstalledCopy.Other.class, InstalledCopy.of(jdk));
    Files.delete(folder.resolve("ae"));
    assertInstanceOf(InstalledCopy.Other.class, InstalledCopy.of(jdk));
  }

  @Test
  void aFolderOfVersionsReachedThroughALinkKeepsItsWrittenPath() throws IOException {
    // The script compares the command's target with the folder it is given as text.
    Path written = Files.createSymbolicLink(root.resolve("written"), root.resolve("versions"));
    Files.delete(link());
    Files.createSymbolicLink(link(), written.resolve("ae-0.6.1/ae"));

    assertEquals(
        new InstalledCopy.FromScript(folder, written, link()),
        InstalledCopy.of(folder.resolve("jdk")));
  }

  private Path link() {
    return root.resolve("bin/ae");
  }

  private Path installed() {
    return root.resolve("installed.txt");
  }

  private void script(int status) throws IOException {
    Files.writeString(
        folder.resolve("libexec/install.sh"),
        "printf '%s\\n' \"$AE_VERSION\" \"$AE_HOME\" \"$AE_BIN\" >'"
            + installed()
            + "'\nexit "
            + status
            + "\n");
  }

  /// Every refusal tells the person what to do next.
  private static void assertRefused(String help, Result result) {
    assertEquals(ExitCode.REFUSED, result.status());
    assertTrue(result.out().contains("AE8031"), result.out());
    assertTrue(result.out().contains("= help: " + help + "\n"), result.out());
  }

  /// What a run wrote and how often it asked for the newest version.
  private record Result(ExitCode status, String out, String err, int requests) {}

  private Result run(String newest, boolean terminal, String typed) throws IOException {
    return run(
        new UpdateCommand(),
        () -> InstalledCopy.of(folder.resolve("jdk")),
        newest,
        terminal,
        typed);
  }

  private Result run(
      UpdateCommand command,
      Supplier<InstalledCopy> copy,
      String newest,
      boolean terminal,
      String typed)
      throws IOException {
    var server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    byte[] file =
        ("{\"format\":\"releases-1\",\"releases\":{\"ae\":\"" + newest + "\"}}")
            .getBytes(StandardCharsets.UTF_8);
    var requests = new AtomicInteger();
    server.createContext(
        "/",
        exchange -> {
          requests.incrementAndGet();
          exchange.sendResponseHeaders(200, file.length);
          exchange.getResponseBody().write(file);
          exchange.close();
        });
    server.start();
    try {
      String address = "http://127.0.0.1:" + server.getAddress().getPort() + "/releases.json";
      Optional<ReleasesFile> releases = ReleasesFile.in(Map.of(ReleasesFile.VARIABLE, address));
      command.in(
          new UpdateCommand.Surroundings(
              copy,
              ReleaseNumber.parse(RUNNING).orElseThrow(),
              releases,
              terminal,
              Optional.of(new UserFolders(root.resolve("settings"), root.resolve("cache")))));
      var out = new ByteArrayOutputStream();
      var err = new ByteArrayOutputStream();
      var events =
          new EventSink(
              Rendering.TEXT,
              new ByteArrayInputStream(typed.getBytes(StandardCharsets.UTF_8)),
              new PrintStream(out, true, StandardCharsets.UTF_8),
              new PrintStream(err, true, StandardCharsets.UTF_8));
      ExitCode status = command.run(root, events);
      return new Result(
          status,
          out.toString(StandardCharsets.UTF_8),
          err.toString(StandardCharsets.UTF_8),
          requests.get());
    } finally {
      server.stop(0);
    }
  }
}
