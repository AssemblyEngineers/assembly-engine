package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Walks the way of a person who has a terminal and no `servers.json`: what each step prints has to
/// be enough for the next one. The fixtures hold the exact texts.
class ServerSetupTest {
  private static final String CREATE =
      "world create hall --assembly bay --dimension minecraft:overworld --min 0,0,0 --max 1,1,1";
  private static final String FETCH = "fetch registry --servers ../servers.json --server sandbox";

  @TempDir Path computer;
  private Path folder;
  private Path servers;

  /// What one run printed, and how it ended.
  private record Result(int status, String out, String err) {}

  @BeforeEach
  void createWorld() throws IOException {
    folder = Files.createDirectory(computer.resolve("hall"));
    servers = computer.resolve("servers.json");
    assertEquals(ExitCode.FINISHED.status(), run(folder, words(CREATE)).status());
  }

  @Test
  void theEntryPrintedForAMissingFileIsAcceptedAsItStands() throws IOException {
    Result missing = run(folder, words(FETCH));
    assertTrue(missing.err().contains("There is no such file yet."), missing.err());

    Files.writeString(servers, atClosedPort(example(missing.err())));
    Result unreachable = run(folder, words(FETCH));

    assertEquals("", unreachable.out());
    assertTrue(unreachable.err().contains("Nothing on this computer answers"), unreachable.err());
    assertTrue(unreachable.err().contains(ServerSetup.guide()), unreachable.err());
  }

  @Test
  void theEntryPrintedForARefusedFileIsAcceptedAsItStands() throws IOException {
    Files.writeString(servers, "{\"sandbox\":{\"key\":\"k\"}}");
    Result refused = run(folder, words(FETCH));
    assertTrue(refused.out().contains("must have the member port."), refused.out());

    Files.writeString(servers, atClosedPort(example(refused.out())));

    assertEquals("", run(folder, words(FETCH)).out());
  }

  @Test
  void theEntryNamesTheWorldForACommandRunBelowIt() throws IOException {
    Path below = Files.createDirectories(folder.resolve("bay/notes"));

    assertEquals(run(folder, words(FETCH)), run(below, words(FETCH)));
  }

  @Test
  void aProgramReadsNoneOfThis() throws IOException {
    assertOnlyEvents(run(folder, json()));
    Files.writeString(servers, "{\"sandbox\":{\"key\":\"k\"}}");
    assertOnlyEvents(run(folder, json()));
  }

  private static void assertOnlyEvents(Result result) {
    assertEquals("", result.err());
    assertTrue(result.out().lines().allMatch(line -> line.startsWith("{\"")), result.out());
    assertFalse(result.out().contains(ServerSetup.guide()), result.out());
    assertFalse(result.out().contains("must have the member"), result.out());
  }

  private static List<String> json() {
    var line = new ArrayList<>(words(FETCH));
    line.addFirst("--json");
    return line;
  }

  /// The JSON a person copies out of the text: from the line with the first brace to the line with
  /// the last one.
  private static String example(String printed) {
    return printed.substring(printed.indexOf("\n{\n") + 1, printed.indexOf("\n}\n") + 3);
  }

  /// The entry with a port nothing listens on, since a real server may hold the printed one.
  private static String atClosedPort(String example) throws IOException {
    try (var socket = new ServerSocket(0, 1, InetAddress.getByAddress(new byte[] {127, 0, 0, 1}))) {
      return example.replace("28741", Integer.toString(socket.getLocalPort()));
    }
  }

  private static List<String> words(String line) {
    return List.of(line.split(" "));
  }

  private static Result run(Path folder, List<String> line) {
    var out = new ByteArrayOutputStream();
    var err = new ByteArrayOutputStream();
    int status =
        Ae.run(
            line,
            folder,
            new PrintStream(out, true, StandardCharsets.UTF_8),
            new PrintStream(err, true, StandardCharsets.UTF_8));
    return new Result(
        status, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
  }
}
