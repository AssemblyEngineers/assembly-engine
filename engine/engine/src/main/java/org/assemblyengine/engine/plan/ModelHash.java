package org.assemblyengine.engine.plan;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.language.CanonicalText;
import org.assemblyengine.engine.language.Formatter;
import org.assemblyengine.engine.language.Headers;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.language.SiteDirectory;
import org.assemblyengine.engine.language.SolvedFiles;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.registry.LockedLibraries;

/// The model hash of the files a site reads: the fingerprint of each file's path and the
/// fingerprint of its canonical form, in path order, with the data files its members name, as raw
/// bytes. Plans made from the same files share it whatever the world held, and a change to a file's
/// layout alone leaves it as it was. Computing it reads no schema and loads no extension, so `ae
/// check` compares the designs with an applied plan without planning the site; the plan's
/// `data_files` says which data files to read.
public final class ModelHash {
  private ModelHash() {}

  /// The model hash of the design files a compiled site read, as a manifest's `model` holds it for
  /// a site that names no data file.
  static String of(List<Site.ModelFile> files) {
    return of(files, List.of());
  }

  /// The model hash of the design files and the data files, each pair in the code point order of
  /// its path.
  static String of(List<Site.ModelFile> files, List<Site.ModelFile> data) {
    var all = new ArrayList<Site.ModelFile>(files);
    all.addAll(data);
    all.sort(Comparator.comparing(Site.ModelFile::path, CodePointOrder.INSTANCE));

    var pairs = new ArrayList<JsonValue>();
    for (Site.ModelFile file : all) {
      pairs.add(
          new JsonArray(List.of(new JsonString(file.path()), new JsonString(file.canonical()))));
    }

    return Fingerprint.of(new JsonArray(pairs)).text();
  }

  /// The model hash of the files the site directory reads now for a plan that names no data file,
  /// or nothing when one of them has no canonical form because it has a syntax finding.
  public static Optional<String> read(Path site) throws EngineIoException {
    return read(site, List.of());
  }

  /// The model hash of the files the site directory reads now, the design files of each library its
  /// `ae.lock` locks among them, with the data files whose paths `dataFiles` lists, each read as
  /// raw bytes. Nothing when the lock is refused, a library is missing, a design has no canonical
  /// form, a reserved read is unsafe (including a failed open), the reserved inventory differs, or
  /// a listed data path is not a regular file of the site or of a library the lock names now. An
  /// unreadable regular raw file is an I/O error. No component is loaded.
  ///
  /// @param dataFiles the paths relative to the site that an accepted plan's `data_files` lists,
  ///   each the path of a data file
  public static Optional<String> read(Path site, List<String> dataFiles) throws EngineIoException {
    Optional<List<String>> libraries = LockedLibraries.paths(site);

    if (libraries.isEmpty()
        || !libraries.get().stream()
            .allMatch(library -> Files.isDirectory(site.resolve(library)))) {
      return Optional.empty();
    }
    return readObserved(
        site, dataFiles, libraries.get(), SolvedFiles.observe(site, libraries.get()));
  }

  /// Recompute a new world's model from visible paths, without ever loading component code.
  public static Optional<String> read(WorldView layout, List<String> dataFiles)
      throws EngineIoException {
    var locked = LockedLibraries.paths(layout);
    if (locked.isEmpty()) return Optional.empty();
    var libraries = locked.orElseThrow();
    for (String library : libraries) {
      if (!Files.isDirectory(layout.root().resolve(library))) return Optional.empty();
    }
    var inventory = SolvedFiles.observe(layout, libraries);
    var files = new ArrayList<Site.ModelFile>();
    for (String path : SiteDirectory.list(layout, libraries)) {
      var text = Formatter.formatDesign(path, SiteDirectory.read(layout.root(), path));
      if (!(text instanceof Outcome.Done<CanonicalText> canonical)) return Optional.empty();
      files.add(new Site.ModelFile(path, Fingerprint.of(canonical.value().bytes()).text()));
    }
    var bindingFiles = SolutionBindings.model(layout, dataFiles);
    if (bindingFiles.isEmpty()) return Optional.empty();
    files.addAll(bindingFiles.orElseThrow());
    return worldData(layout, libraries, dataFiles, inventory).map(data -> of(files, data));
  }

  /// Compare an imported model using the original header supplied by the checked archive reader.
  /// The manifest's data paths are logical. Only their physical locations are used for reads.
  public static Optional<String> readImported(
      WorldView layout, List<String> dataFiles, byte[] originalHeader) throws EngineIoException {
    if (!layout.legacy() || matchingHeader(layout, originalHeader).isEmpty())
      return Optional.empty();
    var locked = LockedLibraries.paths(layout);
    if (locked.isEmpty()) return Optional.empty();
    var libraries = locked.orElseThrow();
    for (String library : libraries) {
      if (!Files.isDirectory(layout.root().resolve(library))) return Optional.empty();
    }
    var inventory = SolvedFiles.observe(layout, libraries);
    var files = importedDesigns(layout, libraries, originalHeader);
    if (files.isEmpty()) return Optional.empty();
    var visible = new ArrayList<String>();
    for (String path : dataFiles) {
      if (path.startsWith("data/")) {
        visible.add(SiteDirectory.dataPath(layout, path));
      } else if (path.startsWith(".ae/libraries/")) {
        visible.add(".ae-world/" + path.substring(".ae/".length()));
      } else {
        return Optional.empty();
      }
    }
    var data = worldData(layout, libraries, visible, inventory);
    if (data.isEmpty()) return Optional.empty();
    var logical = new ArrayList<Site.ModelFile>();
    for (int i = 0; i < dataFiles.size(); i++) {
      logical.add(new Site.ModelFile(dataFiles.get(i), data.orElseThrow().get(i).canonical()));
    }
    return Optional.of(of(files.orElseThrow(), logical));
  }

  /// Recheck the visible headers in case the layout was selected before an edit.
  private static Optional<Headers.Original> matchingHeader(WorldView layout, byte[] originalHeader)
      throws EngineIoException {
    String assemblyPath = layout.assembly() + "/assembly.ae";
    try {
      var original = Headers.original("site.ae", originalHeader);
      var world = Headers.world("world.ae", SiteDirectory.read(layout.root(), "world.ae"));
      var assembly =
          Headers.assembly(assemblyPath, SiteDirectory.read(layout.root(), assemblyPath));
      boolean matches =
          world.name().equals(layout.world())
              && original.name().equals(world.name())
              && original.uses().equals(world.uses())
              && assembly.name().equals(layout.assembly())
              && original.dimension().equals(assembly.dimension())
              && original.bounds().equals(assembly.bounds());
      return matches ? Optional.of(original) : Optional.empty();
    } catch (IllegalArgumentException _) {
      return Optional.empty();
    }
  }

  /// Retain the archived header's original syntax and restore logical paths only for hashing.
  private static Optional<List<Site.ModelFile>> importedDesigns(
      WorldView layout, List<String> libraries, byte[] originalHeader) throws EngineIoException {
    var files = new ArrayList<Site.ModelFile>();
    var original = Formatter.format("site.ae", originalHeader);
    if (!(original instanceof Outcome.Done<CanonicalText> header)) return Optional.empty();
    files.add(new Site.ModelFile("site.ae", Fingerprint.of(header.value().bytes()).text()));
    String prefix = layout.assembly() + "/";
    var paths = SiteDirectory.list(layout, libraries);
    for (String mapped : layout.designPaths().values()) {
      if (!paths.contains(prefix + mapped)) return Optional.empty();
    }
    for (String path : paths) {
      if (path.equals("world.ae") || path.equals(prefix + "assembly.ae")) continue;
      String logical = logicalDesign(layout, path);
      if (logical.equals("site.ae")) return Optional.empty();
      var text = Formatter.formatDesign(path, SiteDirectory.read(layout.root(), path));
      if (!(text instanceof Outcome.Done<CanonicalText> canonical)) return Optional.empty();
      files.add(new Site.ModelFile(logical, Fingerprint.of(canonical.value().bytes()).text()));
    }
    return Optional.of(files);
  }

  /// The validated mapping has at most one entry. Library designs keep their old store prefix.
  private static String logicalDesign(WorldView layout, String path) {
    if (path.startsWith(".ae-world/libraries/")) {
      return ".ae/" + path.substring(".ae-world/".length());
    }
    String local = path.substring(layout.assembly().length() + 1);
    return local.equals(layout.designPaths().get("assembly.ae")) ? "assembly.ae" : local;
  }

  /// Match the complete inventory before using a reserved file. Ordinary data must be below this
  /// assembly or one of its locked libraries.
  private static Optional<List<Site.ModelFile>> worldData(
      WorldView layout,
      List<String> libraries,
      List<String> dataFiles,
      SolvedFiles.Inventory inventory)
      throws EngineIoException {
    var data = new ArrayList<Site.ModelFile>();
    var solved = new ArrayList<String>();
    String prefix = layout.assembly() + "/";
    for (String visible : dataFiles) {
      String path = visible.startsWith(prefix) ? visible.substring(prefix.length()) : visible;
      if (visible.contains("\\")
          || visible.contains("//")
          || visible.contains("/../")
          || visible.contains("/./")
          || !visible.equals(SiteDirectory.dataPath(layout, path))) return Optional.empty();
      byte[] bytes;
      if (SolvedFiles.reserved(path)) {
        var safe = inventory.read(path);
        if (safe.isEmpty()) return Optional.empty();
        solved.add(path);
        bytes = safe.orElseThrow();
      } else {
        if (!isWorldData(layout, libraries, path)) return Optional.empty();
        bytes = SiteDirectory.read(layout.root(), visible);
      }
      data.add(new Site.ModelFile(visible, Fingerprint.of(bytes).text()));
    }
    if (!inventory.entries().stream()
        .map(SolvedFiles.Entry::path)
        .toList()
        .equals(solved.stream().sorted(CodePointOrder.INSTANCE).toList())) return Optional.empty();
    return Optional.of(data);
  }

  /// Apply the original per-owner reserved directory and symlink checks.
  private static boolean isWorldData(WorldView layout, List<String> libraries, String path) {
    if (path.startsWith("data/")) {
      return SiteDirectory.isDataFile(layout.assemblyRoot(), List.of(), path);
    }
    return libraries.stream().anyMatch(library -> path.startsWith(library + "/data/"))
        && SiteDirectory.isDataFile(layout.root(), libraries, path);
  }

  /// Replays a single inventory. An entry observed before design hashing is not reopened as a new
  /// input.
  static Optional<String> readObserved(
      Path site, List<String> dataFiles, List<String> libraries, SolvedFiles.Inventory inventory)
      throws EngineIoException {
    var expected = dataFiles.stream().filter(SolvedFiles::reserved).iterator();
    for (var entry : inventory.entries()) {
      if (!entry.regular() || !expected.hasNext() || !entry.path().equals(expected.next()))
        return Optional.empty();
    }
    if (expected.hasNext()) return Optional.empty();
    for (String path : dataFiles) {
      if (!SolvedFiles.reserved(path) && !SiteDirectory.isDataFile(site, libraries, path))
        return Optional.empty();
    }

    var files = new ArrayList<Site.ModelFile>();
    for (String path : SiteDirectory.list(site, libraries)) {
      switch (Formatter.format(path, SiteDirectory.read(site, path))) {
        case Outcome.Refused<CanonicalText> _ -> {
          return Optional.empty();
        }
        case Outcome.Done<CanonicalText>(var canonical) ->
            files.add(new Site.ModelFile(path, Fingerprint.of(canonical.bytes()).text()));
      }
    }

    var data = new ArrayList<Site.ModelFile>();
    for (String path : dataFiles) {
      byte[] bytes;
      if (SolvedFiles.reserved(path)) {
        var safe = inventory.read(path);
        if (safe.isEmpty()) return Optional.empty();
        bytes = safe.orElseThrow();
      } else bytes = SiteDirectory.read(site, path);
      data.add(new Site.ModelFile(path, Fingerprint.of(bytes).text()));
    }

    return Optional.of(of(files, data));
  }
}
