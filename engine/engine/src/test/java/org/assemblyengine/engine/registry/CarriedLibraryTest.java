package org.assemblyengine.engine.registry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;

/// Pins which entries of a jar are the files of the library it carries, past the two the
/// conformance cases show.
class CarriedLibraryTest {
  private static final String PREFIX = "META-INF/assembly/library/";

  @Test
  void onlyAPathThatNamesTheSameFileOnEveryFileSystemIsALibraryFile() {
    List<String> names =
        Stream.of(
                "library.json",
                "kits/_wide-1/posts.v2.ae",
                "a",
                "a-b",
                "a.ae",
                "a/b",
                "A.ae",
                "kits/Posts.ae",
                ".hidden",
                "two..dots",
                "dot.",
                "../outside",
                "kits/../outside",
                "kits//double",
                "kits/",
                "a b",
                "ä.ae",
                "con\\aux")
            .map(path -> PREFIX + path)
            .toList();

    // `a` is a directory of `a/b`, with names that sort between the two.
    assertEquals(
        Stream.of("a-b", "a.ae", "a/b", "kits/_wide-1/posts.v2.ae", "library.json")
            .map(path -> PREFIX + path)
            .toList(),
        List.copyOf(CarriedLibrary.entries(names)));
  }

  @Test
  void aPathOfMoreThanTwoHundredCharactersIsNoLibraryFile() {
    String longest = PREFIX + "kits/" + "a".repeat(195);
    String longer = PREFIX + "kits/" + "b".repeat(196);

    assertEquals(List.of(longest), List.copyOf(CarriedLibrary.entries(List.of(longest, longer))));
  }

  @Test
  void aJarWithOnlyDirectoryEntriesCarriesNoLibrary() throws IOException {
    var bytes = new ByteArrayOutputStream();
    try (var out = new ZipOutputStream(bytes)) {
      out.putNextEntry(new ZipEntry(PREFIX));
      out.closeEntry();
      out.putNextEntry(new ZipEntry(PREFIX + "kits/"));
      out.closeEntry();
    }

    assertTrue(CarriedLibrary.of(bytes.toByteArray()).isEmpty());
  }

  // The registry refuses such a jar, so a run must not take its component for one with no library.
  @Test
  void aJarWhoseEntriesAllBreakThePathRuleCarriesALibraryWithNoFile() throws IOException {
    var bytes = new ByteArrayOutputStream();
    try (var out = new ZipOutputStream(bytes)) {
      out.putNextEntry(new ZipEntry(PREFIX + "Posts.ae"));
      out.write(1);
      out.closeEntry();
    }

    assertTrue(CarriedLibrary.of(bytes.toByteArray()).orElseThrow().files().isEmpty());
  }
}
