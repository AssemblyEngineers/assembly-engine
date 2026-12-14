package org.assemblyengine.engine.render.asset;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.sync.protocol.Content;

/// Answers, for a cell's content, whether an asset archive has assets for it and what they are: the
/// elements of each model its block state selects, with every face's texture resolved to an entry
/// the archive holds.
///
/// The answer takes five steps, and the first that fails gives the cell no assets:
///
/// 1. Read the block state file of the content's block.
/// 2. Select the models its `variants` or `multipart` choose for the content's properties
///    ([Selection]).
/// 3. For each selected model, follow its `parent` references to a chain of models.
/// 4. Take the `elements` of the first model in the chain that has the member, which must be a
///    non-empty array.
/// 5. Resolve each face's texture, through the `textures` variables of the chain, to an archive
///    entry.
///
/// The archive is a map from entry name to the entry's bytes, in the layout of a resource pack. A
/// resolver reads and parses each file of the archive at most once, so it is not for use by several
/// threads at a time.
public final class AssetResolver {
  private static final String BLOCKSTATES = "blockstates";
  private static final String MODELS = "models";
  private static final String JSON = ".json";
  private static final String VARIABLE = "#";

  // The missing model of the game 1.20.1, `ModelBakery.MISSING_MODEL_MESH`. Its texture entries are
  // the missing texture, which is no entry of any archive, so they are null here and texture
  // resolution gives them no texture.
  private static final AssetJson.Obj MISSING_MODEL =
      AssetJson.parse(
              ("{\"textures\":{\"particle\":null,\"missingno\":null},\"elements\":[{\"from\":[0,0,0],"
                      + "\"to\":[16,16,16],\"faces\":{"
                      + "\"down\":{\"uv\":[0,0,16,16],\"cullface\":\"down\",\"texture\":\"#missingno\"},"
                      + "\"up\":{\"uv\":[0,0,16,16],\"cullface\":\"up\",\"texture\":\"#missingno\"},"
                      + "\"north\":{\"uv\":[0,0,16,16],\"cullface\":\"north\",\"texture\":\"#missingno\"},"
                      + "\"south\":{\"uv\":[0,0,16,16],\"cullface\":\"south\",\"texture\":\"#missingno\"},"
                      + "\"west\":{\"uv\":[0,0,16,16],\"cullface\":\"west\",\"texture\":\"#missingno\"},"
                      + "\"east\":{\"uv\":[0,0,16,16],\"cullface\":\"east\",\"texture\":\"#missingno\"}"
                      + "}}]}")
                  .getBytes(StandardCharsets.UTF_8))
          .orElseThrow();

  private final Map<String, byte[]> entries;

  // A file that is missing or not accepted is kept as a Null, so a lookup is a single get. The map
  // is only read by key, never iterated.
  private final Map<String, AssetJson> files = new LinkedHashMap<>();

  /// Creates a resolver over the entries of an archive.
  ///
  /// @param entries the bytes of each entry by its name in the archive, such as
  ///   `assets/minecraft/models/block/stone.json`
  public AssetResolver(Map<String, byte[]> entries) {
    this.entries = Map.copyOf(entries);
  }

  /// The assets of a content: the models its block state selects, or none when any step fails.
  public StateAssets resolve(Content content) {
    Optional<List<SelectedModel>> models = models(content);

    return models.<StateAssets>map(StateAssets.Found::new).orElseGet(StateAssets.None::new);
  }

  /// Steps 1 and 2 for the content's block, then steps 3 to 5 for each selected model.
  private Optional<List<SelectedModel>> models(Content content) {
    ResourceId block = ResourceId.parse(content.block());
    return file(block.entry(BLOCKSTATES, JSON))
        .flatMap(state ->
            Selection.select(state, content.properties())
                .flatMap(choices -> {
                  var selected = new ArrayList<SelectedModel>();
                  for (Selection.Choice choice : choices) {
                    Optional<SelectedModel> model = selectedModel(choice);
                    if (model.isEmpty()) {
                      return Optional.empty();
                    }
                    selected.add(model.get());
                  }
                  return Optional.of(selected);
                }));
  }

  /// Steps 3 to 5 for one selected model.
  private Optional<SelectedModel> selectedModel(Selection.Choice choice) {
    return chain(choice.model())
        .flatMap(models ->
            firstElements(models)
                .flatMap(elements -> {
                  Map<String, AssetJson> variables = variables(models);
                  return ModelElementReader.read(
                          elements, reference -> texture(reference, variables))
                      .map(list ->
                          new SelectedModel(choice.model().text(), choice.orientation(), list));
                }));
  }

  /// Step 3: the selected model and each model up its `parent` references, nearest first. The chain
  /// ends at a model with no `parent` or with the `parent` `""`, at a `parent` of the path
  /// `builtin/generated` or `builtin/entity`, or at the missing model, which takes the place of any
  /// other `parent` under `builtin/` and of a `parent` naming a model the archive lacks or that is
  /// not readable ([ModelFile]). It is nothing when the selected model is not readable or a model
  /// is named twice.
  private Optional<List<AssetJson.Obj>> chain(ResourceId selected) {
    var named = new LinkedHashSet<ResourceId>();
    var models = new ArrayList<AssetJson.Obj>();
    ResourceId current = selected;

    while (named.add(current)) {
      Optional<AssetJson.Obj> model = file(current.entry(MODELS, JSON)).filter(ModelFile::readable);
      if (model.isEmpty()) {
        if (models.isEmpty()) {
          return Optional.empty();
        }
        models.add(MISSING_MODEL);
        return Optional.of(models);
      }

      models.add(model.get());
      Optional<AssetJson> parent = model.get().member("parent");
      // A readable model's `parent` is a string when it has one, and the game reads `""` as none.
      if (!(parent.isPresent() && parent.get() instanceof AssetJson.Str(String reference))
          || reference.isEmpty()) {
        return Optional.of(models);
      }
      ResourceId next = ResourceId.parse(reference);
      if (next.isBuiltinMarker()) {
        return Optional.of(models);
      }
      // Any other path under `builtin/` is the missing model, and the archive is not read for it.
      if (next.isBuiltin()) {
        models.add(MISSING_MODEL);
        return Optional.of(models);
      }

      current = next;
    }
    return Optional.empty();
  }

  /// Step 4: the `elements` of the first model up the chain that has the member, which must be a
  /// non-empty array.
  private static Optional<AssetJson.Arr> firstElements(List<AssetJson.Obj> chain) {
    for (AssetJson.Obj model : chain) {
      Optional<AssetJson> elements = model.member("elements");
      if (elements.isPresent()) {
        return elements.get() instanceof AssetJson.Arr array && !array.items().isEmpty()
            ? Optional.of(array)
            : Optional.empty();
      }
    }
    return Optional.empty();
  }

  /// The `textures` of every model up the chain, the nearer model winning for a name. Every model
  /// of the chain is readable, so a `textures` it has is an object.
  private static Map<String, AssetJson> variables(List<AssetJson.Obj> chain) {
    var variables = new LinkedHashMap<String, AssetJson>();
    for (AssetJson.Obj model : chain) {
      model
          .member("textures")
          .ifPresent(textures -> {
            if (textures instanceof AssetJson.Obj object) {
              object.members().forEach(variables::putIfAbsent);
            }
          });
    }

    return variables;
  }

  /// Step 5 for one face: replaces `#name` by the entry of that name until the text does not start
  /// with `#`, and then gives the texture that text refers to when the archive holds its entry.
  private Optional<ResourceId> texture(String reference, Map<String, AssetJson> variables) {
    Set<String> replaced = new LinkedHashSet<>();
    String current = reference;
    while (current.startsWith(VARIABLE)) {
      String name = current.substring(VARIABLE.length());
      if (!replaced.add(name) || !(variables.get(name) instanceof AssetJson.Str(String value))) {
        return Optional.empty();
      }
      current = value;
    }

    ResourceId texture = ResourceId.parse(current);
    return entries.containsKey(texture.textureEntry()) ? Optional.of(texture) : Optional.empty();
  }

  /// The accepted file of this entry name, or nothing when the archive lacks it or it is not
  /// accepted.
  private Optional<AssetJson.Obj> file(String entry) {
    AssetJson known = files.get(entry);
    if (known == null) {
      byte[] bytes = entries.get(entry);
      known =
          bytes == null
              ? new AssetJson.Null()
              : AssetJson.parse(bytes)
                  .<AssetJson>map(object -> object)
                  .orElseGet(AssetJson.Null::new);

      files.put(entry, known);
    }
    return known instanceof AssetJson.Obj object ? Optional.of(object) : Optional.empty();
  }
}
