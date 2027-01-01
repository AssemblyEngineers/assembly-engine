package org.assemblyengine.logging;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The files stay within their limits, and nothing in the folder can stop or confuse the next
/// write.
final class LogFilesTest {
  private static final LocalDate DAY = LocalDate.of(2027, 1, 31);
  private static final String LINE = "123456789\n";

  @TempDir Path temp;
  private Path folder;
  private LogFiles files;

  @BeforeEach
  void prepare() {
    folder = temp.resolve("logs");
    files = new LogFiles(folder, "ae", new LogFiles.Limits(20, 100, 14));
  }

  @Test
  void startsANewFileWhenOneIsFullAndEachDay() throws IOException {
    for (int line = 0; line < 3; line++) append(DAY);
    append(DAY.plusDays(1));

    assertEquals(
        List.of("ae-2027-01-31.1.log", "ae-2027-01-31.2.log", "ae-2027-02-01.1.log"), names());
    assertEquals(LINE + LINE, read("ae-2027-01-31.1.log"));
    assertEquals(LINE, read("ae-2027-01-31.2.log"));
  }

  @Test
  void deletesTheOldestFilesToStayUnderTheTotal() throws IOException {
    for (int line = 0; line < 40; line++) {
      append(DAY);
      long total = 0;
      for (String name : names()) total += Files.size(folder.resolve(name));
      assertTrue(total <= 100, "the files take " + total);
    }

    assertEquals("ae-2027-01-31.20.log", last());
    assertEquals(4, names().size());
  }

  @Test
  void sortsFilesByNumberAndNotByName() throws IOException {
    for (int number : List.of(2, 9, 10, 11)) put("ae-2027-01-31." + number + ".log", LINE + LINE);
    append(DAY);

    assertEquals(
        List.of(
            "ae-2027-01-31.10.log",
            "ae-2027-01-31.11.log",
            "ae-2027-01-31.12.log",
            "ae-2027-01-31.9.log"),
        names());
  }

  @Test
  void deletesFilesAfterFourteenDays() throws IOException {
    put("ae-2027-01-16.1.log", LINE);
    put("ae-2027-01-17.1.log", LINE);
    append(DAY);

    assertEquals(List.of("ae-2027-01-17.1.log", "ae-2027-01-31.1.log"), names());
  }

  @Test
  void leavesOtherFilesAlone() throws IOException {
    var others =
        List.of(
            "ae-2020-01-01.1.log.bak",
            "ae-2020-01-01.01.log",
            "ae-2020-99-99.1.log",
            "ae.log",
            "studio-2020-01-01.1.log");
    for (String other : others) put(other, "x".repeat(200));
    append(DAY);

    assertTrue(names().containsAll(others));
    assertEquals(others.size() + 1, names().size());
  }

  /// Each thread stands for a process: they share nothing but the folder.
  @Test
  void writesWhileOthersDeleteTheSameFiles() throws Exception {
    for (int round = 0; round < 50; round++) {
      for (int number = 1; number <= 30; number++) put("ae-2020-01-01." + number + ".log", LINE);
      Files.deleteIfExists(folder.resolve("ae-2027-01-31.1.log"));

      var together = new CyclicBarrier(4);
      Callable<Void> process =
          () -> {
            var own = new LogFiles(folder, "ae", LogFiles.Limits.STANDARD);
            together.await();
            own.append(DAY, LINE.getBytes(StandardCharsets.UTF_8));
            return null;
          };
      try (var threads = Executors.newFixedThreadPool(4)) {
        for (var result : threads.invokeAll(Collections.nCopies(4, process))) result.get();
      }

      assertEquals(List.of("ae-2027-01-31.1.log"), names());
      // One that looks while another writes may leave an empty line.
      assertEquals(LINE.repeat(4), read("ae-2027-01-31.1.log").replaceAll("\n+", "\n"));
    }
  }

  @Test
  void beginsANewLineAfterAnUnfinishedOne() throws IOException {
    put("ae-2027-01-31.1.log", "cut");
    append(DAY);

    assertEquals("cut\n" + LINE, read("ae-2027-01-31.1.log"));
  }

  @Test
  void passesOverAFileItCannotUse() throws IOException {
    Files.createDirectories(folder.resolve("ae-2027-01-31.1.log"));
    append(DAY);

    assertEquals(LINE, read("ae-2027-01-31.2.log"));
  }

  @Test
  void failsWhenTheFolderIsAFile() throws IOException {
    Files.writeString(folder, "");
    assertThrows(IOException.class, () -> append(DAY));
  }

  private void append(LocalDate day) throws IOException {
    files.append(day, LINE.getBytes(StandardCharsets.UTF_8));
  }

  private void put(String name, String text) throws IOException {
    Files.createDirectories(folder);
    Files.writeString(folder.resolve(name), text);
  }

  private String read(String name) throws IOException {
    return Files.readString(folder.resolve(name));
  }

  private String last() throws IOException {
    return names().getLast();
  }

  private List<String> names() throws IOException {
    try (var entries = Files.list(folder)) {
      return entries.map(path -> path.getFileName().toString()).sorted().toList();
    }
  }
}
