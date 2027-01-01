package org.assemblyengine.logging;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/// What must not be in a log file is taken out, and what explains a fault stays.
final class MaskingTest {
  @TempDir Path temp;

  @Test
  void showsTheHomeFolderAsATilde() {
    Path home = temp.resolve("Ada Byron");
    var masking = new Masking(home);

    assertEquals("read ~ now", masking.mask("read " + home + " now"));
    assertFalse(masking.mask("read " + home.resolve("world/a.ae")).contains("Byron"));
    assertFalse(masking.mask("read " + home.resolve("world/a.ae").toUri()).contains("Byron"));
    assertEquals(home + "2", masking.mask(home + "2"));
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "connect to https://play.example.com:8443/map?x=1 | connect to https://[server]/map?x=1",
        "ws://ada:pw@play.example.com/ failed | ws://[server]/ failed",
        "refused: play.example.com/192.0.2.7:25565 | refused: [server]",
        "refused: play.example.com/<unresolved>:25565 | refused: [server]",
        "at 192.0.2.7 | at [server]",
        "at 192.0.2.7:25565. | at [server].",
        "at [2001:db8::7]:25565 | at [server]",
        "at 2001:db8:0:0:0:0:0:7 | at [server]",
        "at fe80::1%en0 | at [server]",
        "java.net.UnknownHostException: play.example.com | java.net.UnknownHostException: [server]",
        "server play.example.com:25565 | server [server]",
      })
  void hidesServers(String line, String masked) {
    assertEquals(masked, mask(line));
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "password=hunter2 rest | password=[removed] rest",
        "{\"authToken\": \"a b\", \"n\": 1} | {\"authToken\": [removed], \"n\": 1}",
        "rcon.password: hunter2 | rcon.password: [removed]",
        "API_KEY=abc | API_KEY=[removed]",
        "--server-token abc --json | --server-token [removed] --json",
        "Authorization: Basic YWRhOnB3 | Authorization: [removed]",
        "sent Bearer abc.def== | sent Bearer [removed]",
        "pushed with ghp_0123456789abcdef | pushed with [removed]",
      })
  void hidesSecrets(String line, String masked) {
    assertEquals(masked, mask(line));
  }

  @Test
  void hidesTheNamesOfOtherUsers() {
    assertEquals("/Users/[user]/x", mask("/Users/grace/x"));
    assertEquals("/home/[user]/x", mask("/home/grace/x"));
    assertEquals("C:\\Users\\[user]\\x", mask("C:\\Users\\grace\\x"));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "ae 0.6.0 on Java 25.0.5.1+1-LTS",
        "  at org.assemblyengine.cli/org.assemblyengine.cli.Main.main(Main.java:1042)",
        "bridge.ae:12:5: unknown element",
        "took 12:34:56 for Foo::add at 10, 64, -20",
        "minecraft:stone_bricks[half=top]",
        "jar:file:///opt/ae/lib/cli.jar!/a",
      })
  void keepsWhatExplainsAFault(String line) {
    assertEquals(line, mask(line));
  }

  @Test
  void staysFastOnLongLines() {
    for (String part :
        List.of("a", "a.", "a-", "1.", "a:", "::", "--", "token", "/home/", "\"", "[", "a/", " ")) {
      String line = part.repeat(LogLine.TEXT_LENGTH / part.length());
      assertTimeoutPreemptively(Duration.ofSeconds(5), () -> mask(line), part);
    }
  }

  private String mask(String line) {
    return new Masking(temp.resolve("nobody")).mask(line);
  }
}
