package org.assemblyengine.build.fixtures;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.UncheckedIOException;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FixtureFilesTest {
  @TempDir Path temp;

  @Test
  void parentCreatingMutationsPreserveTextAndFailures() {
    var files = new FixtureFiles(temp, temp);

    files.writeCreatingParents("nested/file", "é one one");
    files.replaceCreatingParents("nested/file", "one", "two");
    files.appendCreatingParents("nested/file", "!");

    assertEquals("é two two!", files.read("nested/file"));

    assertThrows(
        AssertionError.class, () -> files.replaceCreatingParents("nested/file", "missing", "x"));
    assertThrows(
        UncheckedIOException.class, () -> files.appendCreatingParents("missing/file", "x"));
    assertThrows(
        UncheckedIOException.class, () -> files.writeCreatingParents("nested/file/child", "x"));
    assertThrows(UncheckedIOException.class, () -> files.write("other/file", "x"));
  }
}
