package org.assemblyengine.engine.sync;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.assemblyengine.engine.apply.JsonPaths;
import org.assemblyengine.engine.command.ServerInfo;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.store.StreamingMod;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins what `ae info` reads and leaves behind: the info of the server in the order it gave the
/// dimensions, and a site whose store is laid out gains no file, in particular no lock file.
class ServerInfoReaderTest {
  private static final String KEY = "c3RvcmUta2V5LWZvci1maXh0dXJlcw==";
  private static final Path INFO =
      Path.of(
          System.getProperty("assembly.fixtureRoot"), "streamed-fetch", "info", "response.json");

  @TempDir Path site;

  @Test
  void theInfoIsReadWithoutTakingAStoreLockOrCreatingAnyFile() throws Exception {
    Files.createDirectories(site.resolve(".ae/snapshots"));
    try (StreamingMod mod = StreamingMod.start()) {
      mod.info(200, Files.readAllBytes(INFO));
      Files.writeString(
          site.resolve("servers.json"),
          "{\"main\": {\"key\": \""
              + KEY
              + "\", \"port\": "
              + mod.port()
              + ", \"sandbox\": false, \"sites\": [\""
              + JsonPaths.inString(site.toString())
              + "\"]}}",
          StandardCharsets.UTF_8);
      List<String> before = listing();

      var done =
          assertInstanceOf(Outcome.Done.class, ServerInfoReader.read(site, "servers.json", "main"));

      var info = assertInstanceOf(ServerInfo.class, done.value());
      assertEquals(
          List.of("minecraft:overworld", "minecraft:the_end", "minecraft:the_nether"),
          info.dimensions().stream().map(ServerInfo.Dimension::id).toList());
      assertEquals(before, listing());
    }
  }

  private List<String> listing() throws IOException {
    try (Stream<Path> files = Files.walk(site)) {
      return files
          .map(path -> site.relativize(path).toString())
          .sorted()
          .collect(Collectors.toList());
    }
  }
}
