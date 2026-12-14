package org.assemblyengine.engine.render.asset;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import org.assemblyengine.engine.render.raster.CellBiomes;
import org.assemblyengine.engine.render.raster.Drawing;
import org.assemblyengine.engine.render.raster.Looks;
import org.assemblyengine.engine.render.raster.Texture;
import org.assemblyengine.sync.protocol.Content;

/// Decides how a cell with content is drawn: from the elements of the models its block state
/// selects when the asset archive has assets for it, and as a fallback when it has none. A face
/// whose `tintindex` the content's block gives a color for shows its texture with that color
/// multiplied into it ([BlockColors]), the grass, foliage and water colors being those of the
/// cell's biome ([BiomeColors]). A drawing is made once for each content and tint, and a texture
/// once for each archive entry and color. It is for one run on one thread, like the [AssetResolver]
/// under it.
public final class CellDrawings implements Looks {
  private static final int FALLBACK_COLOR = 0xFF00FF;

  /// A cell drawn as a fallback: a unit cube of one color.
  static final Drawing FALLBACK = Models.fallbackCube(FALLBACK_COLOR);

  private final AssetResolver resolver;
  private final Map<String, byte[]> entries;
  private final BiomeColors biomes;
  // The maps are only read by key, never iterated.
  private final Map<Drawn, Drawing> drawings = new LinkedHashMap<>();
  private final Map<String, Texture> textures = new LinkedHashMap<>();
  private final Map<Colored, Texture> colored = new LinkedHashMap<>();

  /// A texture entry with a block color multiplied into it.
  private record Colored(String entry, int rgb) {}

  /// A content drawn in the colors of a tint.
  private record Drawn(Content content, Tint tint) {}

  /// Drawings from the entries of an asset archive by name, every cell in the plains biome.
  public CellDrawings(Map<String, byte[]> entries) {
    this(entries, BiomeColors.plains());
  }

  /// Drawings from the entries of an asset archive by name, in the colors of the biomes a registry
  /// dump describes.
  public CellDrawings(Map<String, byte[]> entries, BiomeColors biomes) {
    this.entries = Map.copyOf(entries);
    this.resolver = new AssetResolver(this.entries);
    this.biomes = biomes;
  }

  /// How a cell with this content is drawn in the plains biome.
  public Drawing of(Content content) {
    return of(content, CellBiomes.NONE);
  }

  @Override
  public Need need(Content content) {
    return biomes.need(content);
  }

  @Override
  public Drawing of(Content content, CellBiomes cell) {
    Tint tint = biomes.tint(content, cell);
    return drawings.computeIfAbsent(new Drawn(content, tint), this::draw);
  }

  /// The drawing of a content in a tint: its models' elements, or the fallback when the steps find
  /// no assets.
  private Drawing draw(Drawn drawn) {
    return switch (resolver.resolve(drawn.content())) {
      case StateAssets.Found found ->
          Models.draw(
              found.models(),
              (entry, tintindex) -> texture(entry, drawn.content(), tintindex, drawn.tint()));
      case StateAssets.None _ -> FALLBACK;
    };
  }

  /// The texture a face of a cell with this content shows, from its archive entry and its
  /// `tintindex`.
  private Texture texture(String entry, Content content, int tintindex, Tint tint) {
    var rgb = BlockColors.of(content, tintindex, tint);
    if (rgb.isEmpty()) {
      return texture(entry);
    }

    return colored.computeIfAbsent(
        new Colored(entry, rgb.getAsInt()), key -> texture(key.entry()).colored(key.rgb()));
  }

  /// The texture of an archive entry, which the assets steps found to be there. One that is not a
  /// PNG this can read shows the missing texture.
  private Texture texture(String entry) {
    return textures.computeIfAbsent(entry, this::decode);
  }

  private Texture decode(String entry) {
    byte[] bytes = Objects.requireNonNull(entries.get(entry), "the assets steps found the texture");
    return TexturePng.read(bytes).orElse(Texture.MISSING);
  }
}
