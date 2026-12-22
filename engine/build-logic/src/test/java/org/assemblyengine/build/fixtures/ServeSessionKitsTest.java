package org.assemblyengine.build.fixtures;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ServeSessionKitsTest {
  private static final String KIT = "data/kits/wall.aekit";

  @TempDir Path site;

  @Test
  void anOpenKitHasAVersionOfACompile() {
    var buffers = new TreeMap<String, ServeSession.Buffer>();
    buffers.put("site.ae", new ServeSession.Buffer("", 6));
    buffers.put(KIT, new ServeSession.Buffer("", 4));

    assertEquals(
        "{\"data/kits/wall.aekit\":4,\"site.ae\":6}", ServeSession.versions(buffers).toString());
  }

  @Test
  void theDataOfAnOpenKitIsItsTextUnlessItsFileIsNotUtf8() throws IOException {
    Files.createDirectories(site.resolve("data/kits"));
    Files.writeString(site.resolve(KIT), "saved");
    var buffers = Map.of(KIT, new ServeSession.Buffer("open", 1));

    assertArrayEquals(bytes("open"), ServeSession.dataBytes(buffers, site, KIT).orElseThrow());

    byte[] broken = {(byte) 0xff};
    Files.write(site.resolve(KIT), broken);
    assertArrayEquals(broken, ServeSession.dataBytes(buffers, site, KIT).orElseThrow());
  }

  private static byte[] bytes(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }
}
