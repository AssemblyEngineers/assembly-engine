package org.assemblyengine.engine.store;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.assemblyengine.engine.command.DigestPrefix;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins the one rule by which a prefix of a digest names an entry of a directory, for stored files
/// and for plans alike.
class NameMatchTest {
  @TempDir Path directory;

  private void entry(String name) throws IOException {
    Files.createDirectories(directory.resolve(name));
  }

  private NameMatch find(String digits, String head, String tail) throws IOException {
    return NameMatch.find(directory, new DigestPrefix(digits), head, tail, _ -> true);
  }

  @Test
  void aDirectoryThatIsNotThereHasNoEntry() throws IOException {
    assertEquals(
        new NameMatch.None(),
        NameMatch.find(directory.resolve("gone"), new DigestPrefix("a"), "", "", _ -> true));
  }

  @Test
  void anEntryTheCallerDoesNotCountNeitherIsFoundNorMakesAPrefixSeveral() throws IOException {
    entry("abcd");
    entry("abcd copy");

    assertEquals(
        new NameMatch.One("abcd"),
        NameMatch.find(
            directory, new DigestPrefix("abcd"), "", "", entry -> !entry.toString().endsWith("y")));
    assertEquals(new NameMatch.Several(), find("abcd", "", ""));
  }

  @Test
  void namesTheOneEntryThatHasTheHeadThePrefixAndTheTail() throws IOException {
    entry("abcd.json");
    entry("abce.txt");
    entry("bcde.json");

    assertEquals(new NameMatch.One("abcd.json"), find("ab", "", ".json"));
    assertEquals(new NameMatch.One("bcde.json"), find("b", "", ".json"));
    assertEquals(new NameMatch.None(), find("c", "", ".json"));
  }

  @Test
  void aPrefixThatSeveralEntriesHaveIsSeveralUntilItIsLongEnoughToNameOne() throws IOException {
    entry("abcd.json");
    entry("abce.json");

    assertEquals(new NameMatch.Several(), find("ab", "", ".json"));
    assertEquals(new NameMatch.One("abcd.json"), find("abcd", "", ".json"));
  }

  @Test
  void theHeadComesBeforeTheDigitsSoAPlanIsFoundByItsDigitsAfterPDash() throws IOException {
    entry("p-e4747f74a8ae269a");
    entry("p-e4999f74a8ae269a");
    entry("e4747");

    assertEquals(new NameMatch.One("p-e4747f74a8ae269a"), find("e47", "p-", ""));
    assertEquals(new NameMatch.Several(), find("e4", "p-", ""));
    assertEquals(new NameMatch.None(), find("74", "p-", ""));
  }
}
