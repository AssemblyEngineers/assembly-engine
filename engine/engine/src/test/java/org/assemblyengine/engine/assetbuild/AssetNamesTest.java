package org.assemblyengine.engine.assetbuild;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;

/// Pins which entry names the build takes and which it reads as nested jars: the three kinds of
/// asset file in lowercase, a namespace and path of the allowed characters with no name `.` or
/// `..`, and the two folders a mod nests its jars in.
class AssetNamesTest {
  @Test
  void aBlockStateModelOrTextureOfAllowedNamesIsTaken() {
    List<String> taken =
        List.of(
            "assets/minecraft/blockstates/stone.json",
            "assets/minecraft/models/block/stone.json",
            "assets/minecraft/textures/block/stone.png",
            "assets/mod.id-2/textures/block/deep/er/t_x-1.png",
            "assets/a/models/a.b.json",
            "assets/a/models/x.json.json",
            "assets/a/textures/.x.png");

    for (String name : taken) {
      assertEquals(true, AssetNames.takes(name), name);
    }
  }

  @Test
  void aNameOutsideTheFormIsNotTaken() {
    List<String> skipped =
        List.of(
            "assets",
            "assets/",
            "assets/minecraft",
            "assets/minecraft/models/",
            "assets/minecraft/models",
            "assets/minecraft/models/.json",
            "assets/minecraft/models/..json",
            "assets/minecraft/models/...json",
            "assets/minecraft/models/stone.JSON",
            "assets/minecraft/models/stone.png",
            "assets/minecraft/textures/stone.json",
            "assets/minecraft/textures/stone.gif",
            "assets/minecraft/textures/stone.png.mcmeta",
            "assets/minecraft/textures/a/./b.png",
            "assets/minecraft/textures/a/../b.png",
            "assets/minecraft/textures/a//b.png",
            "assets/minecraft/models/Stone.json",
            "assets/minecraft/models/my block.json",
            "assets/./models/x.json",
            "assets/../models/x.json",
            "assets//models/x.json",
            "assets/ModId/models/m.json",
            "assets/minecraft/sounds/x.ogg",
            "assets/minecraft/lang/en_us.json",
            "assets/minecraft/models/x.json/",
            "MyPack/assets/minecraft/models/m.json",
            "data/minecraft/loot_tables/blocks/stone.json",
            "version.json");

    for (String name : skipped) {
      assertEquals(false, AssetNames.takes(name), name);
    }
  }

  @Test
  void aNestedJarIsAJarDirectlyInOneOfTheTwoFolders() {
    assertEquals(true, AssetNames.isNestedJar("META-INF/jars/lib.jar"));
    assertEquals(true, AssetNames.isNestedJar("META-INF/jarjar/lib.jar"));
    assertEquals(true, AssetNames.isNestedJar("META-INF/jars/.jar"));
    assertEquals(false, AssetNames.isNestedJar("META-INF/jars/"));
    assertEquals(false, AssetNames.isNestedJar("META-INF/jars/lib.zip"));
    assertEquals(false, AssetNames.isNestedJar("META-INF/jars/lib.JAR"));
    assertEquals(false, AssetNames.isNestedJar("META-INF/jars/sub/lib.jar"));
    assertEquals(false, AssetNames.isNestedJar("META-INF/jar/lib.jar"));
    assertEquals(false, AssetNames.isNestedJar("META-INF/lib.jar"));
    assertEquals(false, AssetNames.isNestedJar("lib.jar"));
    assertEquals(false, AssetNames.isNestedJar("meta-inf/jars/lib.jar"));
  }
}
