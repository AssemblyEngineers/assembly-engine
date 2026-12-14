package org.assemblyengine.engine.render.asset;

/// A resource `ns:path`, where a reference written without `ns:` is in the namespace `minecraft`.
///
/// @param namespace the namespace
/// @param path the path within the namespace, which can hold `/`
record ResourceId(String namespace, String path) {
  private static final String DEFAULT_NAMESPACE = "minecraft";
  private static final String BUILTIN = "builtin/";
  private static final String GENERATED = "builtin/generated";
  private static final String ENTITY = "builtin/entity";
  private static final String TEXTURES = "textures";
  private static final String PNG = ".png";

  /// Reads a reference, splitting at its first `:`.
  static ResourceId parse(String reference) {
    int colon = reference.indexOf(':');
    if (colon < 0) {
      return new ResourceId(DEFAULT_NAMESPACE, reference);
    }
    return new ResourceId(reference.substring(0, colon), reference.substring(colon + 1));
  }

  /// Whether the text is a resource location: split at its first `:`, a namespace, which may be
  /// empty, of only `a` to `z`, `0` to `9`, `_`, `-` and `.`, and a path of only those and `/`.
  /// Text with no `:` is all path.
  static boolean isLocation(String text) {
    int colon = text.indexOf(':');
    String namespace = colon < 0 ? "" : text.substring(0, colon);
    String path = text.substring(colon + 1);

    return namespace.chars().allMatch(ResourceId::namespaceChar)
        && path.chars().allMatch(c -> c == '/' || namespaceChar(c));
  }

  private static boolean namespaceChar(int c) {
    return (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '-' || c == '.';
  }

  /// The name of the archive entry that holds this resource of a kind, such as `models`, with the
  /// kind's extension.
  String entry(String kind, String extension) {
    return "assets/" + namespace + "/" + kind + "/" + path + extension;
  }

  /// The name of the archive entry that holds this resource as a texture.
  String textureEntry() {
    return entry(TEXTURES, PNG);
  }

  /// Whether the path starts with `builtin/`, which names a model the game builds in and never
  /// reads from the archive.
  boolean isBuiltin() {
    return path.startsWith(BUILTIN);
  }

  /// Whether the path is `builtin/generated` or `builtin/entity`, the built-in models with no
  /// parent, elements or textures. The game's only other built-in model is the missing model.
  boolean isBuiltinMarker() {
    return path.equals(GENERATED) || path.equals(ENTITY);
  }

  /// The reference in its full `ns:path` form.
  String text() {
    return namespace + ":" + path;
  }
}
