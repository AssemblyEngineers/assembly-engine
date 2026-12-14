package org.assemblyengine.engine.render.asset;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import org.assemblyengine.sync.protocol.Content;

/// Builds the entries of an asset archive in the layout of a resource pack, for the tests of the
/// asset steps. JSON is written with single quotes so a test reads as the file does.
final class Archive {
  private final Map<String, byte[]> entries = new LinkedHashMap<>();

  /// Adds the block state file of a block, such as `stone` or `mymod:lamp`.
  Archive blockstate(String block, String json) {
    return put(ResourceId.parse(block).entry("blockstates", ".json"), json(json));
  }

  /// Adds a model, such as `block/stone`.
  Archive model(String id, String json) {
    return put(ResourceId.parse(id).entry("models", ".json"), json(json));
  }

  /// Adds a texture entry; its bytes are not read by the asset steps, only its presence.
  Archive texture(String id) {
    return put(ResourceId.parse(id).entry("textures", ".png"), new byte[] {1});
  }

  /// Adds an entry of any name and bytes.
  Archive entry(String name, byte[] bytes) {
    return put(name, bytes);
  }

  /// A resolver over the entries added so far.
  AssetResolver resolver() {
    return new AssetResolver(entries);
  }

  /// The drawings of cells over the entries added so far.
  CellDrawings drawings() {
    return new CellDrawings(entries);
  }

  /// The scene drawings of cells over the entries added so far.
  SceneDrawings sceneDrawings() {
    return new SceneDrawings(entries);
  }

  /// Adds a texture entry with the bytes of a PNG file, so it can be drawn.
  Archive texture(String id, byte[] png) {
    return put(ResourceId.parse(id).entry("textures", ".png"), png);
  }

  /// The assets of a block with the given properties, written as name and value pairs.
  StateAssets resolve(String block, String... properties) {
    var map = new LinkedHashMap<String, String>();
    for (int i = 0; i < properties.length; i += 2) {
      map.put(properties[i], properties[i + 1]);
    }

    return resolver().resolve(new Content.Plain(block, map));
  }

  /// The bytes of a JSON text written with single quotes.
  static byte[] json(String text) {
    return text.replace('\'', '"').getBytes(StandardCharsets.UTF_8);
  }

  /// An element whose only face, `down`, names this texture.
  static String cube(String texture) {
    return "{'from':[0,0,0],'to':[16,16,16],'faces':{'down':{'texture':'" + texture + "'}}}";
  }

  /// A model with one cube element drawn with the texture.
  static String cubeModel(String texture) {
    return "{'elements':[" + cube(texture) + "]}";
  }

  private Archive put(String name, byte[] bytes) {
    entries.put(name, bytes);

    return this;
  }
}
