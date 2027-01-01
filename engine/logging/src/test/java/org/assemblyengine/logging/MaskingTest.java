package org.assemblyengine.logging;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.fail;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/// What must not be in a log file is taken out, and what explains a fault stays.
final class MaskingTest {
  // How many characters all patterns together may read for each character of a line. Hyphens take
  // the most, about 870, however long the line is.
  private static final long MOST_READS = 2000;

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
        "java.net.ConnectException: play.example.com:25565: Connection refused"
            + " | java.net.ConnectException: [server]: Connection refused",
        "server play.example.ae:25565 | server [server]",
        "server survival:25565: refused | server [server]: refused",
        "connect to monkey:25565 | connect to [server]",
        "connect to play.monkey:25565 failed | connect to [server] failed",
        "ssh ada@play.example.com -p 22 | ssh [server] -p 22",
        "git@play.example.com:org/repo.git | [server]:org/repo.git",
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
        "arguments [apply, --token, hunter2] | arguments [apply, --token, [removed]]",
        "[--password, a b,c]d, --json] | [--password, [removed], --json]",
        "[\"--password\", \"a, b\", \"--json\"] | [\"--password\", [removed], \"--json\"]",
        "--password \"a b\" --json | --password [removed] --json",
        "passphrase: correct horse battery staple | passphrase: [removed]",
        "password=ab,cd;ef, n=1 | password=[removed], n=1",
        "{\"password\":\"ab\\\"cd\"} | {\"password\":[removed]}",
        "token: 0123456789abcdef | token: [removed]",
        "token: hunter2 rest | token: [removed] rest",
        "invalid token: 1234 | invalid token: [removed]",
        "{\\\"password\\\":\\\"a b\\\",\\\"n\\\":1} | {\\\"password\\\":[removed],\\\"n\\\":1}",
        "{\\\"password\\\":\\\"a\\\\\\\"b\\\",\\\"n\\\":1} | {\\\"password\\\":[removed],\\\"n\\\":1}",
      })
  void hidesSecrets(String line, String masked) {
    assertEquals(masked, mask(line));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{\"hills\":{\"key\":\"%s\",\"port\":28756}}",
        "{\"key\" : \"%s\", \"port\" : 28756}",
        "{\\\"key\\\":\\\"%s\\\",\\\"port\\\":28756}",
        "key=%s",
        "key = %s",
        "key:%s",
        "server.key:%s",
        "key: %s",
        "key %s",
        "SyncConfig[key=%s, port=28754]",
        "serverKey=%s rest",
        "SERVER_KEY=%s rest",
        "X-Assembly-Key: %s",
        "Authorization: Bearer %s",
        "{authorization=[Bearer %s]}",
        "key             = %s",
        "backup = 1\nkey            %s\nport = 2",
        "sent key %s to it",
        "{\"key\":      \"%s\"}",
        "{\"key\":\n      \"%s\"\n}",
        "{\\\\\\\"key\\\\\\\":\\\\\\\"%s\\\\\\\"}",
        "-Dkey=%s",
        "serverkey=%s",
        "SERVERKEY=%s",
        "--key %s",
        "--server-key %s",
        "[--key, %s]",
      })
  void hidesTheKeyOfAServer(String line) {
    for (String key :
        List.of(
            "0123456789abcdef".repeat(4),
            "Abc_0123456789-".repeat(3) + "~+/.x==",
            "Zq3v+w8LmT5rKc2NpYb7HsDf4GjAe9UdQw12/5678Zx=",
            // Starts like a port.
            "12345.Zq3vXw8LmT5rKc2NpYb7HsDf4GjAe9Ud",
            // Starts like a token of another service, but goes on after its end.
            "sk-abcdefghij1234.Zq3vXw8LmT5rKc2N")) {
      String masked = mask(line.replace("%s", key));
      assertFalse(masked.contains(key.substring(0, 4)), masked);
      assertFalse(masked.contains(key.substring(key.length() - 4)), masked);
    }
  }

  @Test
  void hidesAShortKeyOfAServerAndKeepsTheRest() {
    assertEquals(
        "{\"a\":{\"key\":[removed],\"port\":1}}", mask("{\"a\":{\"key\":\"live\",\"port\":1}}"));
    assertEquals("S[key=[removed], port=1]", mask("S[key=live, port=1]"));
    assertEquals("{\"apiKey\":[removed],\"port\":1}", mask("{\"apiKey\":\"live\",\"port\":1}"));
    assertEquals("port 1\nkey [removed]\na 2", mask("port 1\nkey live\na 2"));
  }

  /// A rule for paths or servers must not take the name of a secret and leave its value.
  @Test
  void hidesSecretsWhateverStandsBesideThem() {
    var before =
        List.of(
            "",
            "HOME=/home/grace ",
            "HOME=/home/grace USER=grace ",
            "ae --root /home/Grace Hopper ",
            "C:\\Users\\grace ",
            "GET https://play.example.com/home/login?",
            "/home/login?a=b&",
            "at play.example.com:25565 ",
            "at 192.0.2.7 ",
            "ssh ada@play.example.com ",
            "/home/grace serverKey ",
            "unknown key: ",
            "unknown token: ",
            "bad key: {",
            "[--root, /home/grace, ");
    var secrets =
        List.of(
            "API_TOKEN=%s",
            "access_token=ab:%s",
            "token=ab;%s",
            "password=\"%s\"",
            "--token %s",
            "--password %s",
            "--server-key %s",
            "--token, %s]",
            "SERVER_KEY=%s",
            "API_TOKEN      = %s",
            "secret:        %s",
            "\"token\":     \"%s\"",
            "serverKey = %s",
            "key %s",
            "\"key\": \"%s\"");
    assertNoSecretIsLeft(before, secrets);
  }

  @Test
  void hidesSecretsThatAreJoinedToAnAddressOrAPath() {
    var before =
        List.of(
            "GET https://play.example.com?",
            "ws://play.example.com:25565?v=2&",
            "{url=https://play.example.com;",
            "[url=https://play.example.com,",
            "https://play.example.com:8443#",
            "https://play.example.com(",
            "Server[https://play.example.com][",
            "https://play.example.com?a_long_name_of_an_option_",
            "/home/grace#",
            "root=/home/grace&");
    assertNoSecretIsLeft(
        before,
        List.of(
            "key=%s",
            "serverKey=%s",
            "SERVER_KEY = %s",
            "token=%s",
            "key=\"%s\"",
            "server.key: %s",
            "key %s",
            "{\"key\": \"%s\"}"));
  }

  @Test
  void hidesTheValueOfASecretOptionAfterEverySeparator() {
    var secrets = new ArrayList<String>();
    for (String option :
        List.of("--key", "--server-key", "--api-key", "--token", "--password", "--secret")) {
      for (String separator : List.of(" ", "   ", "=", ":", " = ", " : ", ": ", "= ", " =", ", ")) {
        secrets.add(option + separator + "%s");
        secrets.add(option + separator + "'%s'");
        secrets.add(option + separator + "\"%s\"");
      }
    }
    assertNoSecretIsLeft(List.of("", "ae publish ", "[publish, "), secrets);
  }

  private void assertNoSecretIsLeft(List<String> before, List<String> secrets) {
    String value = "Ab1c/Qz9+Wm4xT7vR2nK8sL5pD3gH6jF0bY/Ue";
    for (String start : before) {
      for (String secret : secrets) {
        for (String end :
            List.of("", "&v=2", " PATH=/bin", " at /home/grace/x", " to monkey:25565")) {
          String line = start + secret.replace("%s", value) + end;
          String masked = mask(line);
          for (String part : List.of("Ab1c", "Qz9", "F0bY", "/Ue")) {
            assertFalse(masked.contains(part), () -> line + " became " + masked);
          }
        }
      }
    }
  }

  /// The word after such a secret goes as well, since it may be the value of the setting.
  @Test
  void hidesASecretThatLooksLikeTheNameOfASetting() {
    assertEquals("rejected key: [removed] access", mask("rejected key: live-key: no access"));
    assertEquals("password=[removed] rest", mask("password=\"my token= x y\" rest"));
    assertEquals("token=[removed]", mask("token=live-key="));
  }

  @Test
  void findsAKeyInTheTextOfASettingsFile() {
    String key = "0123456789abcdef".repeat(4);
    assertEquals("{\"a\":\"port = 1\\nkey = [removed]", mask("{\"a\":\"port = 1\\nkey = " + key));
    assertEquals("the key [removed] is wrong", mask("the key \"" + key + "\" is wrong"));
  }

  @Test
  void hidesNamesThatFollowTheWordKey() {
    assertEquals("no key: [removed]", mask("no key: /home/Grace Hopper/keys/server.pem"));
    assertEquals("key: [removed]", mask("key: C:\\Users\\Grace Hopper\\a"));
    assertEquals(
        "no key: [removed] [server]", mask("no key: java.net.UnknownHostException: hills"));
  }

  @Test
  void findsTheEndOfAPasswordThatEndsInABackslash() {
    assertEquals(
        "{\\\"password\\\":[removed]} could not read deck.ae:12",
        mask("{\\\"password\\\":\\\"ab\\\\\\\\\\\"} could not read deck.ae:12"));
  }

  @Test
  void hidesPrivateKeys() {
    // Put together here, so that no search for leaked keys takes this file for one.
    String start = "-----BEGIN RSA PRIVATE" + " KEY-----\nabc\n";
    assertEquals("a [removed] b", mask("a " + start + "-----END RSA PRIVATE" + " KEY----- b"));
    assertEquals("a [removed]", mask("a " + start + "cut off"));
  }

  @Test
  void findsNoHomeFolderWhereThereIsNone() {
    assertEquals("plan a.ae", new Masking(Path.of("")).mask("plan a.ae"));
  }

  @Test
  void hidesTheNamesOfOtherUsers() {
    assertEquals("C:\\Users\\[user]\\x", mask("C:\\Users\\Grace Hopper\\x"));
    assertEquals("C:\\Users\\[user]\\x", mask("C:\\Users\\Ada van Dyk\\x"));
    assertEquals("/home/[user]/x", mask("/home/Grace Hopper 2/x"));
    assertEquals("/home/[user]/x", mask("/home/Grace (Hopper)/x"));
    assertEquals("C:\\Users\\[user]\\x", mask("C:\\Users\\Mary Key\\x"));
    assertEquals("\"C:\\\\Users\\\\[user]\\\\x\"", mask("\"C:\\\\Users\\\\Mary Key\\\\x\""));
    assertEquals("/home/[user]/x", mask("/home/Mary Jane Key/x"));
    assertEquals("/home/[user]/x", mask("/home/Ann Smith-Key/x"));
    assertEquals("/Users/[user] was read", mask("/Users/grace was read"));
    assertEquals("read /Users/[user], wrote a/b", mask("read /Users/grace, wrote a/b"));
    assertEquals("/home/[user] and then/or", mask("/home/grace and then/or"));
    assertEquals("copied /home/[user] to ~/a", mask("copied /home/grace to ~/a"));
    assertEquals("/home/[user] has 12/20 files", mask("/home/grace has 12/20 files"));
    assertEquals("/Users/[user]/x", mask("/Users/grace/x"));
    assertEquals("/home/[user]/x", mask("/home/grace/x"));
    assertEquals("C:\\Users\\[user]\\x", mask("C:\\Users\\grace\\x"));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "ae 0.6.0 on Java 25.0.5.1+1-LTS",
        "  at org.assemblyengine.cli/org.assemblyengine.cli.Main.main(Main.java:1042)",
        "sample.ae:12:5: unknown element",
        "{\"key\":\"p-fa33de085ac59a25:r-000000000001\",\"state\":\"done\"}",
        "{\"key\":\"fidelity:2d02e58e929617ca469986dd534c0382a62bb57c6a0e55c7a11adab466aa44f8:17\"}",
        "{\"key\":\"sha256:b427550bfcd0b3c0509d147bd023af44f7434766b8bd85a63de3e4c6528ac2cb\"}",
        "snapshot b427550bfcd0b3c0509d147bd023af44f7434766b8bd85a63de3e4c6528ac2cb",
        "the key is missing, turkey=3",
        "bad key:\n  at org.example.Plan.read(Plan.java:12)",
        "key p-fa33de085ac59a25:r-000000000001",
        "Duplicate key org.assemblyengine.engine.registry.Lock (attempted merging values 1 and 2)",
        "unknown key sites/main/elements/sample-deck.ae in the plan",
        "the key \"span\" is unknown",
        "took 12:34:56 for Foo::add at 10, 64, -20",
        "minecraft:stone_bricks[half=top]",
        "jar:file:///opt/ae/lib/cli.jar!/a",
        "build.gradle.kts:64: unresolved reference",
        "unexpected token: foo in sample.ae",
        "org.example.TokenException: unexpected element",
        "  at java.base@25.0.5/java.lang.Thread.run(Thread.java:1474)",
        "org.example.Plan@1f2e3d.",
      })
  void keepsWhatExplainsAFault(String line) {
    assertEquals(line, mask(line));
  }

  @Test
  void staysFastOnLongLines() {
    for (String part :
        List.of(
            "a",
            "a.",
            "a-",
            "1.",
            "a:",
            "::",
            "--",
            "token",
            "/home/",
            "\"",
            "[",
            "a/",
            " ",
            "a@",
            "password",
            "key",
            "key ",
            "key\u00a0",
            "key=\\\"",
            "key\n",
            "\n",
            "--key-",
            "key\\",
            "\\",
            "token: ",
            "--token, ",
            "key: key=",
            "key: \"key\": ",
            "token          ",
            ",key",
            "?a-key=",
            "/home/a ",
            "/home/a B C",
            "password:\\\"",
            "\\\\\\\"",
            "-----BEGIN PRIVATE" + " KEY-----",
            "password=\"")) {
      String line = part.repeat(LogLine.LONGEST_TEXT / part.length());
      var reads = new Reads(part, MOST_READS * line.length());
      String masked = line;
      for (Masking.Rule rule : new Masking(temp.resolve("nobody")).rules()) {
        masked = rule.apply(new CountedText(masked, reads));
      }
      assertEquals(mask(line), masked);
    }
  }

  private String mask(String line) {
    return new Masking(temp.resolve("nobody")).mask(line);
  }

  /// Counts the characters that the patterns read. Unlike the time, this is the same on a busy
  /// machine. It fails at the limit, because a pattern that reads far too much may not end.
  private static final class Reads {
    private final String part;
    private final long limit;
    private long count;

    Reads(String part, long limit) {
      this.part = part;
      this.limit = limit;
    }

    void add() {
      count++;
      if (count > limit) {
        fail("more than " + limit + " characters read in a line of: " + part);
      }
    }
  }

  /// A text that counts each character a pattern reads from it.
  private record CountedText(String text, Reads reads) implements CharSequence {
    @Override
    public int length() {
      return text.length();
    }

    @Override
    public char charAt(int index) {
      reads.add();
      return text.charAt(index);
    }

    @Override
    public CharSequence subSequence(int start, int end) {
      return text.subSequence(start, end);
    }

    @Override
    public String toString() {
      return text;
    }
  }
}
