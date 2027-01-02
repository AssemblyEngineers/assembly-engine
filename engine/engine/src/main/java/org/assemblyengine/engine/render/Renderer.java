package org.assemblyengine.engine.render;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.command.ImageKind;
import org.assemblyengine.engine.command.RenderCamera;
import org.assemblyengine.engine.command.RenderOutcome;
import org.assemblyengine.engine.command.RenderRequest;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.SiteDirectory;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.plan.directory.DirectoryTree;
import org.assemblyengine.engine.plan.directory.PlanPaths;
import org.assemblyengine.engine.plan.directory.PlanReader;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.render.asset.AssetArchive;
import org.assemblyengine.engine.render.asset.BiomeColors;
import org.assemblyengine.engine.render.asset.CellDrawings;
import org.assemblyengine.engine.render.raster.Frame;
import org.assemblyengine.engine.render.raster.Png;
import org.assemblyengine.engine.render.raster.Pose;
import org.assemblyengine.engine.render.raster.Rasterizer;
import org.assemblyengine.engine.render.raster.Scene;
import org.assemblyengine.engine.render.raster.View;
import org.assemblyengine.engine.store.SnapshotLoad;
import org.assemblyengine.engine.store.SnapshotStore;
import org.assemblyengine.engine.store.StoredFindings;
import org.assemblyengine.world.snapshot.SnapshotTiles;
import org.jspecify.annotations.Nullable;

/// Renders one image of a plan and adds or replaces its entry and image file in the plan's
/// `renders/`.
///
/// A run takes these steps in order, and the first that refuses ends the run. The methods below
/// follow the same order:
///
/// 1. Read the plan and check that it has the view (`render`).
/// 2. Read the stored snapshot the plan was compiled against and check its dimension (`snapshot`).
/// 3. Open the asset archive (`assets`).
/// 4. Check `renders/` against the rules files at rest allow (`directory`). One that breaks a rule
///    is replaced by this run's entry and image alone, and the files it held when the run listed it
///    are what the run removes, unless the run moves the camera: it is then refused with
///    `renders_broken` before anything is written.
/// 5. Draw the view: build the scene, rasterize it and encode the PNG (`draw`).
/// 6. Write the image and the record under scratch names and move them into place, the image first,
///    then remove what a replaced `renders/` still holds (`storeRendered`, `moveAll`, `clear`).
///
/// The package `asset` reads the archive and draws a cell from its models. The package `raster`
/// holds the view's pose, the scene, the rasterizer and the PNG writer. This package holds the run
/// and the `renders/` directory it keeps.
///
/// A run reads no other file, loads no extension code, and changes no file outside `renders/`. A
/// refusal, or a failure before the first removal or move, leaves every file as it was. A cell with
/// content is drawn from the models the archive selects for it, and as a fallback when the archive
/// has no assets for it.
public final class Renderer {
  private static final String RENDERS = "renders";
  // A move with `REPLACE_EXISTING` alone removes the target and then renames, so a rename that
  // fails after the removal loses the target. An atomic move is one rename, which either replaces
  // the target or leaves it as it was, so a reader never sees half of a file.
  private static final StandardCopyOption ATOMIC = StandardCopyOption.ATOMIC_MOVE;

  private final Path site;
  private final @Nullable WorldView layout;
  private final Runnable afterStep;

  /// A renderer for the site directory, which is the working directory of the command.
  public Renderer(Path site) {
    this(site, () -> {});
  }

  /// Uses the selected plan's namespace and shared snapshot store for world renders.
  public Renderer(WorldView layout) {
    site = layout.root();
    this.layout = layout;
    afterStep = () -> {};
  }

  /// A renderer that runs `afterStep` after the listing of `renders/` and after each file operation
  /// of its moves into `renders/` and of its clearing of a replaced `renders/`, where a test stops
  /// the process as a kill would or lets another run act.
  Renderer(Path site, Runnable afterStep) {
    this.site = site;
    this.layout = null;
    this.afterStep = afterStep;
  }

  /// Renders the image the request asks for, or refuses. A failure to read or write a file is an
  /// I/O failure.
  public RenderOutcome render(RenderRequest request) throws EngineIoException {
    return switch (layout == null
        ? PlanReader.read(site, request.planId())
        : PlanReader.read(layout, request.planId())) {
      case Reading.Refused(var refused) ->
          refuse(
              layout == null
                  ? PlanReader.unreadable(request.planId(), refused.cause())
                  : PlanReader.unreadable(layout, request.planId(), refused.cause()));
      case Reading.Accepted(var plan) when !RenderInputs.views(plan).contains(request.view()) ->
          refuse(planFinding(request.planId(), Cause.UNKNOWN_VIEW));
      case Reading.Accepted(var plan) -> snapshot(plan, request);
    };
  }

  /// Binds the stored snapshot named by the plan's `info.snapshot`. A plan blocked by a dimension
  /// mismatch can still declare a view with a frame, so check the dimension before opening assets.
  private RenderOutcome snapshot(PlanReading.Accepted plan, RenderRequest request)
      throws EngineIoException {
    String digest = new Fingerprint(plan.origin().snapshot()).digits();
    var store = layout == null ? new SnapshotStore(site) : new SnapshotStore(layout);
    return switch (store.loadSnapshot(new DigestPrefix(digest))) {
      case Outcome.Done<SnapshotLoad>(var loaded)
          when !plan.dimension().equals(loaded.snapshot().dimension()) ->
          refuse(StoredFindings.otherDimension(loaded, digest));
      case Outcome.Done<SnapshotLoad>(var loaded) -> assets(plan, loaded.snapshot(), request);
      case Outcome.Refused<SnapshotLoad> unusable -> new RenderOutcome.Refused(unusable.findings());
    };
  }

  /// Opens the asset archive, which must be a zip file whose entries have distinct names.
  private RenderOutcome assets(
      PlanReading.Accepted plan, SnapshotTiles snapshot, RenderRequest request)
      throws EngineIoException {
    return switch (AssetArchive.open(request.assets(), site.resolve(request.assets()))) {
      case Outcome.Refused<AssetArchive> refused -> new RenderOutcome.Refused(refused.findings());
      case Outcome.Done<AssetArchive> opened ->
          directory(
              new RenderInputs(
                  plan,
                  snapshot,
                  opened.value().fingerprint(),
                  new CellDrawings(
                      opened.value().entries(), biomes(request.planId(), opened.value()))),
              request);
    };
  }

  /// The colors of the biomes the plan's own `registry.json` describes, over the colormaps of the
  /// archive. A plan whose dump holds no biomes, such as one made before they were dumped, gives
  /// the plains in every cell. The plan reader checked the file against its schema, so a file that
  /// does not read here as canonical JSON gives no biomes either.
  private BiomeColors biomes(String planId, AssetArchive archive) throws EngineIoException {
    String shown = planDirectory(planId) + "/" + PlanPaths.REGISTRY;
    byte[] bytes;
    try {
      bytes = Files.readAllBytes(site.resolve(shown));
    } catch (IOException e) {
      throw new EngineIoException(shown, "reading the registry dump of the plan", e);
    }

    return CanonicalJson.read(bytes) instanceof ReadResult.Accepted(var registry)
        ? BiomeColors.of(BiomeColors.entriesOf(registry), archive.entries())
        : BiomeColors.plains();
  }

  /// Reads the plan's `renders/`. One that keeps every rule gives the entries the run adds to or
  /// replaces one of. One that breaks a rule gives none, and the run removes what it held, other
  /// than its own files, once its own are in place. The listing comes before the check, so a file
  /// that another run moves in after the listing is never one this run removes. Two runs at once
  /// can still leave a record that names an image another run removed, and the next run finds that
  /// `renders/` broken and renders over it.
  private RenderOutcome directory(RenderInputs inputs, RenderRequest request)
      throws EngineIoException {
    String renders = planDirectory(request.planId()) + "/" + RENDERS;
    WorldView.checkPublication(site, site.resolve(renders));
    List<Path> held = held(site.resolve(renders), renders);
    afterStep.run();
    return switch (checked(site.resolve(renders), renders, inputs)) {
      // A moved camera never renders over what a default run would have repaired, since that would
      // remove the images of the view's own pose, which a review record may cite.
      case Reading.Refused<RendersFile.Manifest> _ when !request.camera().isDefault() ->
          refuse(
              new Finding.Named(
                  Code.RENDER_PLAN,
                  Cause.RENDERS_BROKEN,
                  new Place.WholeFile(renders),
                  request.planId()));
      case Reading.Refused<RendersFile.Manifest> _ ->
          draw(inputs, request, new Existing(List.of(), held), renders);
      case Reading.Accepted<RendersFile.Manifest> kept ->
          draw(inputs, request, new Existing(kept.value().entries(), List.of()), renders);
    };
  }

  /// Everything under `renders/` but the directory itself, parents before their children, or
  /// nothing when there is no directory.
  private static List<Path> held(Path directory, String shown) throws EngineIoException {
    if (!Files.isDirectory(directory)) {
      return List.of();
    }
    try {
      return DirectoryTree.paths(directory).stream()
          .filter(path -> !path.equals(directory))
          .toList();
    } catch (IOException e) {
      throw new EngineIoException(shown, "listing the renders", e);
    }
  }

  /// What `renders/` holds that the run keeps.
  ///
  /// @param entries the entries of a `renders/` that keeps every rule, and none for one that breaks
  ///   a rule
  /// @param stale the files and directories a `renders/` that broke a rule held when the run listed
  ///   it, which the run removes but for its own files, and none for one that keeps every rule
  private record Existing(List<RendersFile.Entry> entries, List<Path> stale) {}

  /// Reads a `renders/` as [RendersDirectory#read] does, or throws an engine fault when the heap
  /// cannot hold what checking it takes, which are the pictures it decodes and the scenes it works
  /// the counts out from. The run then ends with `failed`, and it has written nothing yet.
  static Reading<RendersFile.Manifest> checked(Path directory, String shown, RenderInputs inputs)
      throws EngineIoException {
    try {
      return RendersDirectory.read(directory, shown, inputs);
    } catch (OutOfMemoryError full) {
      throw new EngineFault(
          "render-fits-in-memory", "the heap cannot hold the check of " + shown, full);
    }
  }

  /// Draws the view, or records its failure when it is `top` or `iso` and the plan has no cells and
  /// so no frame.
  private RenderOutcome draw(
      RenderInputs inputs, RenderRequest request, Existing existing, String renders)
      throws EngineIoException {
    String view = request.view();
    ImageKind image = request.image();
    Optional<Frame> frame = inputs.frame(view);
    Optional<RenderCamera> moved =
        request.camera().isDefault() ? Optional.empty() : Optional.of(request.camera());

    if (frame.isEmpty()) {
      var failed =
          new RendersFile.Entry.Failed(view, image, moved, RenderInputs.noCellsEntry(view));
      storeFailed(manifest(request, existing.entries(), failed), renders, existing);
      return new RenderOutcome.ViewFailed(RenderInputs.noCells(view));
    }

    Drawn drawn =
        drawn(new Drawing(inputs, frame.get(), view, inputs.look(view), image, request.camera()));
    RendersFile.Entry.Rendered rendered = drawn.entry();

    byte[] manifest = manifest(request, existing.entries(), rendered);

    storeRendered(manifest, drawn, renders, existing.stale());
    return new RenderOutcome.Rendered(renders + "/" + rendered.imageName());
  }

  /// A view drawn in memory: the entry that records it and its image file.
  static final class Drawn {
    private final RendersFile.Entry.Rendered entry;
    private final byte[] png;

    /// Takes ownership of the image file's bytes, which the caller must not change afterwards.
    Drawn(RendersFile.Entry.Rendered entry, byte[] png) {
      this.entry = entry;
      this.png = png;
    }

    /// The entry that records the image.
    RendersFile.Entry.Rendered entry() {
      return entry;
    }

    /// The image file's bytes, which no one may change.
    byte[] png() {
      return png;
    }
  }

  /// Draws a view with a frame, or throws an engine fault when the heap cannot hold what drawing it
  /// takes, so that the run ends with `failed` before it writes any file. The scene's cells, the
  /// image's rows and the PNG are each allocated here, and whichever one the heap refuses, what the
  /// others took is unreachable once the error leaves them, so the run can still report the fault.
  static Drawn drawn(Drawing drawing) {
    try {
      Scene scene = drawing.inputs().scene(drawing.frame(), drawing.image());
      byte[] rows =
          Rasterizer.draw(
              scene, Pose.of(drawing.look(), drawing.frame(), drawing.camera()), drawing.image());

      byte[] png = Png.encode(rows);

      return new Drawn(
          new RendersFile.Entry.Rendered(
              drawing.view(),
              drawing.image(),
              drawing.camera().isDefault() ? Optional.empty() : Optional.of(drawing.camera()),
              drawing.inputs().assets(),
              drawing.frame(),
              scene.counts(),
              Fingerprint.of(png).text()),
          png);
    } catch (OutOfMemoryError full) {
      throw new EngineFault(
          "render-fits-in-memory",
          "the heap cannot hold the " + drawing.view() + " view's drawing",
          full);
    }
  }

  /// The inputs that give one drawing its scene and pose.
  record Drawing(
      RenderInputs inputs,
      Frame frame,
      String view,
      View look,
      ImageKind image,
      RenderCamera camera) {}

  /// The record with the entry added, or replacing the entry of its view, image and camera slot,
  /// and every other entry kept. A moved camera's entry so never replaces the default pose's.
  private static byte[] manifest(
      RenderRequest request, List<RendersFile.Entry> existing, RendersFile.Entry entry) {
    var entries = new ArrayList<>(existing);
    entries.removeIf(entry::sameSlot);
    entries.add(entry);

    entries.sort(RendersFile.Entry.ORDER);
    return RendersFile.write(new RendersFile.Manifest(request.planId(), entries));
  }

  /// Writes the record and the entry's image. Both are written under scratch names first and then
  /// moved into place, the image first, so a write that fails before its first removal or move
  /// leaves the files as they were. What a replaced `renders/` held is then removed, but for the
  /// two files.
  ///
  /// @param manifest the bytes of the record
  /// @param drawn the drawn image to write beside it
  /// @param renders the directory they go to, relative to the site
  /// @param stale what a replaced `renders/` held
  private void storeRendered(byte[] manifest, Drawn drawn, String renders, List<Path> stale)
      throws EngineIoException {
    Path directory = site.resolve(renders);
    String image = drawn.entry().imageName();
    var staged = new ArrayList<Path>();
    try {
      WorldView.checkManagedParent(site, directory);
      Files.createDirectories(directory);
      Path imageFile = stage(drawn.png(), staged);
      Path manifestFile = stage(manifest, staged);
      moveAll(
          directory, List.of(new Move(imageFile, image), new Move(manifestFile, RendersFile.NAME)));
      clear(directory, stale, Set.of(image, RendersFile.NAME));
    } catch (IOException e) {
      removeAll(staged, e);
      throw new EngineIoException(renders, "writing the renders", e);
    }
  }

  /// Writes the record of a failed view, which has no image. The record is written under a scratch
  /// name and moved into place, and what a replaced `renders/` held is then removed but for the
  /// record.
  private void storeFailed(byte[] manifest, String renders, Existing existing)
      throws EngineIoException {
    Path directory = site.resolve(renders);
    var staged = new ArrayList<Path>();
    try {
      WorldView.checkManagedParent(site, directory);
      Files.createDirectories(directory);
      Path manifestFile = stage(manifest, staged);
      moveAll(directory, List.of(new Move(manifestFile, RendersFile.NAME)));
      clear(directory, existing.stale(), Set.of(RendersFile.NAME));
    } catch (IOException e) {
      removeAll(staged, e);
      throw new EngineIoException(renders, "writing the renders", e);
    }
  }

  /// A staged file and the name of the file of `renders/` it is moved onto.
  record Move(Path staged, String name) {}

  /// Moves each staged file onto its target in `renders/`, in order, each by one atomic move. A
  /// directory at the target is removed first with what it holds, as a stray file is, since a move
  /// cannot replace one. The renderer's step runs after each removal and move.
  void moveAll(Path directory, List<Move> moves) throws IOException {
    for (Move move : moves) {
      Path target = directory.resolve(move.name());
      removeDirectoryAt(target);
      Files.move(move.staged(), target, ATOMIC);
      afterStep.run();
    }
  }

  /// Removes the directory at the path, children before their parents, or nothing when the path is
  /// not a directory. A link is not followed.
  private void removeDirectoryAt(Path path) throws IOException {
    if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
      for (Path inside : DirectoryTree.paths(path).reversed()) {
        Files.deleteIfExists(inside);
        afterStep.run();
      }
    }
  }

  /// Removes what a replaced `renders/` held but the named files, children before their
  /// directories. A file another run already removed is no failure. What lay in a directory that
  /// the move of a file onto its name removed is gone, and a path below a file is not a path, so a
  /// path whose parent is no directory is left. The renderer's step runs after each path.
  private void clear(Path directory, List<Path> stale, Set<String> keep) throws IOException {
    for (Path path : stale.reversed()) {
      if (!kept(directory, path, keep)) {
        if (Files.isDirectory(
            Objects.requireNonNull(path.getParent()), LinkOption.NOFOLLOW_LINKS)) {
          Files.deleteIfExists(path);
        }
        afterStep.run();
      }
    }
  }

  /// Whether the path is one of the named files. On a volume that ignores case a name that differs
  /// from a kept one in case alone is that file, so removing it would remove the kept file.
  private static boolean kept(Path directory, Path path, Set<String> keep) throws IOException {
    String name = SiteDirectory.relative(directory, path);
    if (keep.contains(name)) {
      return true;
    }

    for (String other : keep) {
      if (name.equalsIgnoreCase(other)) {
        Optional<Object> key = fileKey(path);
        if (key.isPresent() && key.equals(fileKey(directory.resolve(other)))) {
          return true;
        }
      }
    }
    return false;
  }

  /// The key the file system gives the file at the path without following a link, or nothing when
  /// there is no such file or the file system gives no key.
  private static Optional<Object> fileKey(Path path) throws IOException {
    try {
      return Optional.ofNullable(
          Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS)
              .fileKey());
    } catch (NoSuchFileException _) {
      return Optional.empty();
    }
  }

  /// A scratch file in `.ae/plans`, beside the plan directories, so that a stray one never sits in
  /// `renders/` where it would break the rule that `renders/` holds only the record and the image
  /// files.
  private Path stage(byte[] bytes, List<Path> staged) throws IOException {
    Path file =
        SiteDirectory.createScratchFile(
            layout == null ? site.resolve(PlanPaths.PLANS) : layout.store(), "render");
    staged.add(file);
    Files.write(file, bytes);
    return file;
  }

  /// Removes the scratch files a failed write left, and keeps the failure that caused it.
  private static void removeAll(List<Path> staged, IOException failure) {
    for (Path file : staged) {
      try {
        Files.deleteIfExists(file);
      } catch (IOException cleanup) {
        failure.addSuppressed(cleanup);
      }
    }
  }

  private static RenderOutcome refuse(Finding finding) {
    return new RenderOutcome.Refused(List.of(finding));
  }

  private String planDirectory(String planId) {
    return layout == null ? PlanPaths.directory(planId) : PlanPaths.source(layout, planId);
  }

  private Finding planFinding(String planId, Cause cause) {
    var place = new Place.WholeFile(planDirectory(planId));
    return new Finding.Named(Code.RENDER_PLAN, cause, place, planId);
  }
}
