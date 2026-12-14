package org.assemblyengine.engine.render.asset;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.engine.render.raster.CellBiomes;
import org.assemblyengine.engine.render.raster.Face;
import org.assemblyengine.engine.render.raster.Looks;
import org.assemblyengine.sync.protocol.Content;

/// Decides how a scene tile draws a cell with content, by the same steps a render takes: from the
/// elements of the models its block state selects when the asset archive has assets for it, as the
/// fallback cube when it has none, and as nothing for air. Each face of each element is one
/// [SceneQuad] with whole-number corners ([SceneFaces]), its texture named as `ns:path`, its tint
/// from [BlockColors] and its opacity from the first frame of its texture ([TexturePng#opaque]).
///
/// A drawing is made once for each block state and an opacity once for each texture. Like the
/// [AssetResolver] under it, an instance is for one request on one thread.
public final class SceneDrawings {
  private static final Set<String> AIR =
      Set.of("minecraft:air", "minecraft:cave_air", "minecraft:void_air");
  private static final int FALLBACK_COLOR = 0xFF00FF;
  private static final int NO_TINT = -1;
  // The group of the quads whose face has no `cullface`, after the six sides.
  private static final int UNCULLED = Face.values().length;
  private static final SceneDrawing.Quads NOTHING = new SceneDrawing.Quads(List.of());
  private static final SceneDrawing.Quads FALLBACK = cube(FALLBACK_COLOR, Hiding.HIDES);

  private final Map<String, byte[]> entries;
  private final AssetResolver resolver;
  private final BiomeColors biomes;
  // The maps are only read by key, never iterated.
  private final Map<Drawn, SceneDrawing> drawings = new LinkedHashMap<>();
  private final Map<String, Boolean> opaque = new LinkedHashMap<>();
  private final Map<Integer, SceneDrawing.Quads> flats = new LinkedHashMap<>();

  /// Whether the quads of a cube of one color hide what they cover.
  private enum Hiding {
    /// The fallback, which stands for a block and hides as one does.
    HIDES,
    /// A flat cube that marks a design cell and hides nothing.
    HIDES_NOTHING
  }

  /// A block state drawn in the colors of a tint.
  private record Drawn(Content state, Tint tint) {}

  /// Drawings from the entries of an asset archive by name, none of them for a request that names
  /// no archive, every cell in the plains biome.
  public SceneDrawings(Map<String, byte[]> entries) {
    this(entries, BiomeColors.plains());
  }

  /// Drawings from the entries of an asset archive by name, in the colors of the biomes a registry
  /// dump describes.
  public SceneDrawings(Map<String, byte[]> entries, BiomeColors biomes) {
    this.entries = Map.copyOf(entries);
    this.resolver = new AssetResolver(this.entries);
    this.biomes = biomes;
  }

  /// How a cell with this content is drawn in the plains biome. Only its block and properties are
  /// read.
  public SceneDrawing of(Content content) {
    return of(content, CellBiomes.NONE);
  }

  /// Which biomes decide how a cell with this content is drawn: the biome of the cell for a block
  /// that takes a color from it, and for any other block that holds water, since the water takes
  /// the biome's color.
  public Looks.Need need(Content content) {
    Looks.Need need = biomes.need(content);
    boolean tintsWater = Liquid.of(content) == Liquid.WATER && biomes.hasBiomes();
    return need == Looks.Need.NONE && tintsWater ? Looks.Need.OWN : need;
  }

  /// The color of the water of a cell, as `0xRRGGBB`.
  ///
  /// @param cell the biomes of the cell, read as far as [#need] says they matter
  public int waterColor(CellBiomes cell) {
    return biomes.waterColor(cell);
  }

  /// Whether the asset archive holds an entry.
  public boolean holds(String entry) {
    return entries.containsKey(entry);
  }

  /// How a cell with this content is drawn, in the colors of its biome. Only its block and
  /// properties are read.
  ///
  /// @param cell the biomes of the cell, read as far as [#need] says they matter
  public SceneDrawing of(Content content, CellBiomes cell) {
    Content state =
        content instanceof Content.WithPayload entity
            ? new Content.Plain(entity.block(), entity.properties())
            : content;
    return drawings.computeIfAbsent(new Drawn(state, biomes.tint(state, cell)), this::draw);
  }

  /// A flat cube of one color, the drawing of a design cell that is cleared or in conflict: the
  /// quads of the fallback, which hide nothing.
  ///
  /// @param tint the color as `0xRRGGBB`
  public SceneDrawing.Quads flat(int tint) {
    return flats.computeIfAbsent(tint, color -> cube(color, Hiding.HIDES_NOTHING));
  }

  /// The drawing of a block state: nothing for air, the fallback when the steps find no assets, and
  /// otherwise the quads of its models.
  private SceneDrawing draw(Drawn drawn) {
    Content content = drawn.state();
    if (AIR.contains(content.block()) || Liquid.isOnlyLiquid(content)) {
      return NOTHING;
    }

    return switch (resolver.resolve(content)) {
      case StateAssets.None _ -> FALLBACK;
      case StateAssets.Found found -> fromModels(found.models(), content, drawn.tint());
    };
  }

  /// The quads of the selected models in the order the game draws them: by the cull group of each
  /// face, the side of its `cullface` once turned and then the faces with none, and within a group
  /// by model, element and side, which is the order they are made in here.
  private SceneDrawing fromModels(List<SelectedModel> models, Content content, Tint tint) {
    boolean inRange =
        models.stream().flatMap(model -> model.elements().stream()).allMatch(ModelElement::inRange);
    if (!inRange) {
      return new SceneDrawing.OutOfRange();
    }

    var groups = new ArrayList<List<SceneQuad>>();
    for (int group = 0; group <= UNCULLED; group++) {
      groups.add(new ArrayList<>());
    }
    int ordinal = 0;
    for (SelectedModel model : models) {
      for (ModelElement element : model.elements()) {
        for (SceneQuad quad : quads(element, ordinal++, model.orientation(), content, tint)) {
          groups.get(quad.cull().map(Face::ordinal).orElse(UNCULLED)).add(quad);
        }
      }
    }
    return new SceneDrawing.Quads(groups.stream().flatMap(List::stream).toList());
  }

  /// The quads of an element's faces, in the order of the sides whatever the order of the file.
  ///
  /// @param ordinal the place of the element among the elements of the drawing
  private List<SceneQuad> quads(
      ModelElement element, int ordinal, Orientation orientation, Content content, Tint tint) {
    var quads = new ArrayList<SceneQuad>();
    for (Face side : Face.values()) {
      ModelElement.Face face = element.faces().get(side.name().toLowerCase(Locale.ROOT));
      if (face == null) {
        continue;
      }

      int color = BlockColors.of(content, face.tintindex(), tint).orElse(NO_TINT);
      var look =
          new SceneQuad.Look(
              Optional.of(face.resource()), color, element.shade(), opaque(face.texture()));
      var source =
          new SceneQuad.Source(
              SceneFaces.cull(face, orientation), ordinal, SceneFaces.cubeLike(element));
      quads.add(new SceneQuad(look, SceneFaces.numbers(side, element, face, orientation), source));
    }
    return quads;
  }

  /// Whether the texture of an archive entry, which the assets steps found to be there, hides what
  /// its faces cover.
  private boolean opaque(String entry) {
    return opaque.computeIfAbsent(
        entry,
        name ->
            TexturePng.opaque(
                Objects.requireNonNull(entries.get(name), "the assets steps found the texture")));
  }

  /// A unit cube of one color with no texture, as the game's missing model has it: a face for each
  /// side with the `uv` `[0,0,16,16]`, its own side as its `cullface` and its light shading it.
  private static SceneDrawing.Quads cube(int color, Hiding hiding) {
    var zero = List.of(new AssetJson.Num("0"), new AssetJson.Num("0"), new AssetJson.Num("0"));
    var full = List.of(new AssetJson.Num("16"), new AssetJson.Num("16"), new AssetJson.Num("16"));
    var uv = List.of(zero.getFirst(), zero.getFirst(), full.getFirst(), full.getFirst());
    var unturned = new Orientation(0, 0, false);
    var look = new SceneQuad.Look(Optional.empty(), color, true, hiding == Hiding.HIDES);

    var quads = new ArrayList<SceneQuad>();
    for (Face side : Face.values()) {
      String name = side.name().toLowerCase(Locale.ROOT);
      var face = new ModelElement.Face("", "", uv, name, 0, NO_TINT);
      var faces = new LinkedHashMap<String, ModelElement.Face>();
      faces.put(name, face);
      var element = new ModelElement(zero, full, true, new ModelElement.None(), faces, true);
      var source = new SceneQuad.Source(Optional.of(side), 0, true);
      quads.add(new SceneQuad(look, SceneFaces.numbers(side, element, face, unturned), source));
    }
    return new SceneDrawing.Quads(quads);
  }
}
