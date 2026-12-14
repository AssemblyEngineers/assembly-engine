package org.assemblyengine.sync.mod.v1_20_1;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Runs the saved-record provenance checks through Fabric's production mixin transformer.
class StorageProvenanceTest {
  @TempDir Path folder;

  @Test
  void transformedStoragePreservesFailureOriginsAndQueuedRecords() throws Exception {
    var classpath =
        new LinkedHashSet<>(
            List.of(System.getProperty("java.class.path").split(File.pathSeparator)));
    for (ClassLoader loader = getClass().getClassLoader();
        loader != null;
        loader = loader.getParent()) {
      if (loader instanceof URLClassLoader urls) {
        for (URL url : urls.getURLs()) {
          classpath.add(Path.of(url.toURI()).toString());
        }
      }
    }

    Path log = folder.resolve("storage-provenance.log");
    var process =
        new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Dfabric.development=true",
                "-Dfabric.unitTest=true",
                "-cp",
                String.join(File.pathSeparator, classpath),
                "org.assemblyengine.sync.mod.v1_20_1.StorageProvenanceLaunch",
                folder.toString())
            .directory(folder.toFile())
            .redirectErrorStream(true)
            .redirectOutput(log.toFile())
            .start();

    boolean finished = process.waitFor(60, TimeUnit.SECONDS);
    if (!finished) {
      process.destroyForcibly().waitFor();
    }

    String output = Files.readString(log, StandardCharsets.UTF_8);
    System.out.print(output);

    assertTrue(finished, output);
    assertEquals(0, process.exitValue(), output);
    assertTrue(output.contains("Storage provenance checks passed"), output);
  }
}
