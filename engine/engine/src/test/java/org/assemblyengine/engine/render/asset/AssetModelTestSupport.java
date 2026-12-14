package org.assemblyengine.engine.render.asset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

/// Shared archive setup and selection assertions for the asset model tests.
final class AssetModelTestSupport {
  static final StateAssets NONE = new StateAssets.None();
  static final String FACE = "{'texture':'block/t'}";

  private static final String STONE_STATE = "{'variants':{'':{'model':'block/m'}}}";

  private AssetModelTestSupport() {}

  /// An archive whose block `stone` selects the model `block/m` and which holds texture `block/t`.
  static Archive archive() {
    return new Archive().blockstate("stone", STONE_STATE).texture("block/t");
  }

  static SelectedModel only(StateAssets assets) {
    var found = assertInstanceOf(StateAssets.Found.class, assets);
    assertEquals(1, found.models().size());

    return found.models().getFirst();
  }

  static void assertNoAssets(String model) {
    assertEquals(NONE, archive().model("block/m", model).resolve("minecraft:stone"), model);
  }

  static String textureEntry(String name) {
    return "assets/minecraft/textures/" + name + ".png";
  }

  static String element(String members) {
    return "{'from':[0,0,0],'to':[16,16,16]" + members + "}";
  }

  static String rotated(String axis, String angle) {
    return element(
        ",'rotation':{'origin':[8,8,8],'axis':"
            + axis
            + ",'angle':"
            + angle
            + "},'faces':{'up':"
            + FACE
            + "}");
  }
}
