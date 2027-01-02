package org.assemblyengine.engine.language;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.command.ResourceLocation;
import org.assemblyengine.engine.conversion.authority.ConversionPermit;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.layout.ElementScope;
import org.assemblyengine.engine.layout.WorldFormat;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.extension.api.space.Box;
import org.jspecify.annotations.Nullable;

/// Validate both headers and the format before exposing any world paths.
public final class OpenedWorld extends WorldView {
  public static final String WORLD = "world.ae";
  public static final String ACTIVATION = ".ae-world/.activation-pending";
  public static final String CONVERSION_MESSAGE =
      "This folder is a site from ae 0.5. This version works with worlds. "
          + "Run ae world convert --assembly <name> --preview to see what would change; "
          + "<name> is a name you choose for the design.";

  public static final String READ_ONLY =
      "This world uses shared claims. Some commands are unavailable.";

  private static final String UNSUPPORTED_SHARED =
      "This command doesn't work yet in a world with several assemblies. "
          + "Run ae world inspect to see the assemblies.";

  private static final String ASSEMBLY = "assembly.ae";
  private static final String STORE = ".ae-world";
  private static final String FORMAT = STORE + "/format.json";
  private static final String MARKER = ".ae-conversion";
  private static final List<String> COMPETING = List.of("receipts", "index");

  /// An assembly directory must not occupy a path reserved for previous history or ownership.
  public static void checkAssemblyName(String assembly) {
    ElementScope.of(assembly);
    if (COMPETING.contains(assembly)) throw new IllegalArgumentException("Reserved assembly name.");
  }

  /// Creation and addition use the same arguments before generating a header or a path.
  public static void checkAssembly(String assembly, String dimension, Box bounds) {
    checkAssemblyName(assembly);
    Objects.requireNonNull(bounds);
    if (!ResourceLocation.isValid(dimension)) {
      throw new IllegalArgumentException("Invalid dimension.");
    }
  }

  private final List<Yields.Pair> yields;
  private final Set<String> assemblies;
  private final byte[] worldHeader;
  private final byte[] assemblyHeader;
  private final Fingerprint formatFingerprint;

  /// Keep the validated identities together so paths and selectors share a single scope.
  private OpenedWorld(
      Path root,
      Headers.World world,
      Headers.Assembly assembly,
      Map<String, WorldFormat> formats,
      Set<String> assemblies,
      byte[] worldHeader,
      byte[] assemblyHeader,
      Fingerprint formatFingerprint) {
    super(
        root,
        world.name(),
        world.uses(),
        assembly.name(),
        assembly.dimension(),
        assembly.bounds(),
        formats);
    yields = world.yields();
    this.assemblies = assemblies;
    this.worldHeader = worldHeader;
    this.assemblyHeader = assemblyHeader;
    this.formatFingerprint = formatFingerprint;
  }

  /// Reconstruct the single-assembly history identity from the checked activation inputs. The
  /// declaration fence still applies to every ordinary open and write.
  public static OpenedWorld activationHistory(Path root, String assemblyName, byte[] earlier)
      throws IOException {
    var worldBytes = checkedWorldBytes(root);
    var world = worldHeader(worldBytes);
    var path = assemblyName + "/" + ASSEMBLY;
    checkAssemblyName(assemblyName);
    var assemblyBytes = read(root, path);
    var assembly = assembly(path, assemblyBytes);
    var formats = WorldFormat.readAssemblies(earlier, world.name(), List.of(assemblyName));
    var features = Objects.requireNonNull(formats.get(assemblyName)).features();
    if (!assembly.name().equals(assemblyName)
        || !world.yields().isEmpty()
        || features.contains(WorldFormat.SHARED_CLAIMS)) {
      throw new Invalid(FORMAT, "Expected the earlier activation declaration.");
    }
    checkActivationFormat(root, earlier, features);
    return new OpenedWorld(
        root,
        world,
        assembly,
        formats,
        Set.of(assemblyName),
        worldBytes,
        assemblyBytes,
        Fingerprint.of(earlier));
  }

  /// The earlier declaration must still be installed or have been replaced under the fence.
  private static void checkActivationFormat(Path root, byte[] earlier, List<String> features)
      throws IOException {
    var current = read(root, FORMAT);
    if (java.util.Arrays.equals(current, earlier)) return;
    var enabled = new ArrayList<>(features);
    enabled.add(WorldFormat.SHARED_CLAIMS);
    if (!Files.isRegularFile(root.resolve(ACTIVATION), LinkOption.NOFOLLOW_LINKS)
        || !java.util.Arrays.equals(current, WorldFormat.withFeatures(earlier, enabled))) {
      throw new Invalid(FORMAT, "Changed activation declaration.");
    }
  }

  /// Bind the same headers that admitted this assembly to a spatial check. A second disk read could
  /// otherwise use different bounds from the candidate filter.
  Map<String, byte[]> headers() {
    return Map.of(WORLD, worldHeader.clone(), assembly() + "/" + ASSEMBLY, assemblyHeader.clone());
  }

  /// A removal binds the declaration and the exact headers that admitted this assembly.
  public Map<String, Fingerprint> headerInputs() {
    return Map.of(
        FORMAT,
        formatFingerprint,
        WORLD,
        Fingerprint.of(worldHeader),
        assembly() + "/" + ASSEMBLY,
        Fingerprint.of(assemblyHeader));
  }

  /// The current assembly names come from the same header inventory as the selected view.
  public List<String> assemblyNames() {
    return assemblies.stream().sorted().toList();
  }

  /// Direct rules from the checked root header, ordered by loser then winner.
  public List<Yields.Pair> yields() {
    return yields;
  }

  /// Recheck editable header bytes against the same assembly identities during a scoped capture.
  Headers.World capturedWorld(byte[] bytes) {
    if (!features().contains(WorldFormat.SHARED_CLAIMS)) return Headers.world(WORLD, bytes);
    var world = Headers.capturedWorld(WORLD, bytes);
    Yields.checkNames(world.yields(), assemblies);
    return world;
  }

  /// Require the final opener's own view or its direct publication before reading any files.
  public static void requireValidated(WorldView view) {
    if (!issuedBy(view, OpenedWorld.class)) {
      throw new IllegalArgumentException("Expected a validated world.");
    }
  }

  /// A retained layout cannot authorize writes after the declaration changes. Check before creating
  /// a lock and again after waiting for another writer to release it.
  public static void requireWritable(WorldView view) throws EngineIoException {
    requireDeclaration(view, Publication.ORDINARY);
  }

  /// Shared publication and its recovery require the same declaration.
  public static void requireSharedPublication(OpenedWorld view) throws EngineIoException {
    requireDeclaration(view, Publication.SHARED_PLAN);
  }

  /// The declaration must match the operation that needs the lock.
  private enum Publication {
    ORDINARY,
    SHARED_PLAN
  }

  /// Revalidate the same declaration on both sides of a lock wait.
  private static void requireDeclaration(WorldView view, Publication access)
      throws EngineIoException {
    requireValidated(view);
    try {
      checkManagedParent(view.root(), view.store());
      checkActivation(view.root());
      var current = WorldFormat.read(read(view.root(), FORMAT), view.world(), view.assembly());
      checkActivation(view.root());
      if (current.features().contains(WorldFormat.SHARED_CLAIMS)
              != (access == Publication.SHARED_PLAN)
          || !current.features().equals(view.features())
          || !current.legacyHistory().equals(view.legacyHistory())
          || !current.designPaths().equals(view.designPaths())) {
        throw new Invalid(FORMAT, "The world declaration changed. Reopen the world.");
      }
    } catch (IOException | IllegalArgumentException failure) {
      throw new EngineIoException(FORMAT, "checking write access", new IOException(failure));
    }
  }

  /// Finds the enclosing root without treating a lock or a store as a header.
  public static OpenedWorld discover(Path directory) throws IOException {
    return writable(discoverAll(directory));
  }

  /// Settlement can select the world without selecting the publishing assembly.
  public static List<OpenedWorld> discoverAll(Path directory) throws IOException {
    Path found = enclosing(checkedDirectory(directory));
    if (found == null) throw new NoWorld(WORLD);
    return readAll(found);
  }

  /// The root that discovery would open. Opening it can still be refused, which is a world with
  /// something wrong and not a folder without one.
  public static Optional<Path> enclosingRoot(Path directory) throws IOException {
    return Optional.ofNullable(enclosing(checkedDirectory(directory)));
  }

  /// Use the same root and conversion boundaries as discovery without opening a world.
  public static Optional<Invalid> conversionRequired(Path directory) throws IOException {
    Path found = enclosing(checkedDirectory(directory));
    if (found == null) return Optional.empty();
    checkFence(found);
    return originalSite(found);
  }

  /// Only the absence of an enclosing header permits checking a prospective world. A failed open
  /// must still refuse the request.
  public static Path infoRoot(Path directory) throws IOException {
    Path root = checkedDirectory(directory);
    Path found = enclosing(root);
    if (found != null) return open(found).root();
    checkNewRoot(root, null);
    return root;
  }

  /// Choose the outermost marker so a nested world cannot hide its enclosing root.
  private static @Nullable Path enclosing(Path candidate) {
    Path found = null;
    for (Path current = candidate; current != null; current = current.getParent()) {
      if (exists(current.resolve(MARKER))
          || exists(current.resolve(WORLD))
          || exists(current.resolve("site.ae"))) {
        found = current;
      }
    }
    return found;
  }

  /// Check the same root boundaries as discovery before reserving a new world store.
  public static Path requireNew(Path directory, String assembly) throws IOException {
    Path root = checkedDirectory(directory);
    checkNewRoot(root, assembly);
    return root;
  }

  /// Before choosing an assembly, info can check only the fixed reservations.
  private static void checkNewRoot(Path root, @Nullable String assembly) throws IOException {
    checkAncestors(root);
    Path physical = root.toRealPath();
    if (!physical.equals(root)) checkAncestors(physical);
    checkFence(root);
    var reserved =
        assembly == null
            ? List.of(STORE, "world.lock", ASSEMBLY, "ae.lock")
            : List.of(STORE, assembly, "world.lock", ASSEMBLY, "ae.lock");
    for (String name : reserved) {
      if (present(root.resolve(name))) throw new Invalid(name, "Path already exists.");
    }
    if (oldStore(root)) {
      throw new Invalid(".ae", "Existing plans or ownership.");
    }
    checkCompeting(root);
    var existing = assemblyHeaders(root, Scan.CREATE);
    if (!existing.isEmpty()) throw new Invalid(existing.getFirst(), "Existing assembly header.");
  }

  /// An alias such as the system temporary directory can have two sets of enclosing roots.
  private static void checkAncestors(Path root) throws IOException {
    for (Path current = root; current != null; current = current.getParent()) {
      for (String name : List.of(WORLD, "site.ae", MARKER)) {
        Path candidate = current.resolve(name);
        if (present(candidate)) {
          throw new Invalid(
              root.relativize(candidate)
                  .toString()
                  .replace(candidate.getFileSystem().getSeparator(), "/"),
              "Existing world, site or conversion. Choose a different folder for the new world.");
        }
      }
    }
  }

  /// A failed lookup must never count as proof that a path is available.
  private static boolean present(Path path) throws IOException {
    if (Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) return false;
    Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
    return true;
  }

  /// Opens exactly the given root. Does not acquire locks, recover work or create files.
  public static OpenedWorld open(Path directory) throws IOException {
    return writable(readAll(directory));
  }

  /// Inspect every declared assembly without issuing a layout for commands or recovery.
  public static List<OpenedWorld> readAll(Path directory) throws IOException {
    Path root = checkedDirectory(directory);
    checkFence(root);
    var layouts = readLayouts(root);
    checkFence(root);
    return layouts;
  }

  /// A scoped read must never choose an assembly by directory order or element name.
  public static OpenedWorld readAssembly(Path directory, String assembly) throws IOException {
    return selectAssembly(readAll(directory), assembly);
  }

  /// Choose an exact assembly from an already checked inventory.
  public static OpenedWorld selectAssembly(List<OpenedWorld> views, String assembly)
      throws Invalid {
    for (var view : views) {
      if (view.assembly().equals(assembly)) return view;
    }
    throw new UnknownAssembly(assembly);
  }

  /// Only a single direct assembly header in the capture can select a live assembly. Never resolve
  /// an untrusted source path against the filesystem.
  public static OpenedWorld readCapture(Path root, Set<String> sources) throws IOException {
    var headers = sources.stream().filter(path -> path.matches("[^/]+/assembly[.]ae")).toList();
    if (!sources.contains(WORLD) || headers.size() != 1) {
      throw new Invalid(ASSEMBLY, "Expected one captured assembly.");
    }
    String header = headers.getFirst();
    return readAssembly(root, header.substring(0, header.indexOf('/')));
  }

  /// Existing commands use single-assembly history and cannot safely recover shared claims.
  private static OpenedWorld writable(List<OpenedWorld> views) throws Invalid {
    var view = views.getFirst();
    if (view.features().contains(WorldFormat.SHARED_CLAIMS)) {
      throw new Invalid(FORMAT, UNSUPPORTED_SHARED);
    }
    return view;
  }

  /// Revalidate the selected identities and archive location without discovering assemblies or
  /// reading any designs. The session has already selected its assembly.
  public static void checkComponentInputs(WorldView selected) throws IOException {
    requireValidated(selected);
    Path root = checkedDirectory(selected.root());
    checkFence(root);
    var world = worldHeader(checkedWorldBytes(root));
    if (!world.name().equals(selected.world())) throw new Invalid(WORLD, "World changed.");
    String path = selected.assembly() + "/" + ASSEMBLY;
    if (!Files.isDirectory(selected.assemblyRoot(), LinkOption.NOFOLLOW_LINKS)) {
      throw new Invalid(path, "Missing assembly or unsafe directory.");
    }
    var assembly = assembly(path, read(root, path));
    checkManagedParent(root, root.resolve(STORE).resolve("components"));
    formats(root, world.name(), List.of(assembly), read(root, FORMAT));
  }

  /// Only a locked conversion can check its own private staged projection before publication.
  public static OpenedWorld openStaged(ConversionPermit permit) throws IOException {
    return writable(readLayouts(checkedDirectory(permit.checkedStage())));
  }

  /// A competing or already converted root cannot be offered for conversion.
  private static Optional<Invalid> originalSite(Path root) throws Invalid {
    if (!exists(root.resolve("site.ae"))) return Optional.empty();
    checkOriginal(root);
    if (exists(root.resolve(WORLD))) {
      throw new Invalid("site.ae", "Competing site and world headers.");
    }
    return Optional.of(new Invalid("site.ae", CONVERSION_MESSAGE));
  }

  /// Check the root header and competing evidence before accepting the world identity.
  private static byte[] checkedWorldBytes(Path root) throws IOException {
    var original = originalSite(root);
    if (original.isPresent()) throw original.orElseThrow();
    checkCompeting(root);
    return read(root, WORLD);
  }

  /// Verify all identities and competing evidence even during a private comparison.
  private static List<OpenedWorld> readLayouts(Path root) throws IOException {
    byte[] worldBytes = checkedWorldBytes(root);
    Headers.World world = worldHeader(worldBytes);
    var initialFormat = initialFormat(root);
    var paths = assemblyHeaders(root, Scan.OPEN);
    var assemblies = new ArrayList<Headers.Assembly>();
    var headers = new java.util.LinkedHashMap<String, byte[]>();
    for (String path : paths) {
      byte[] bytes = read(root, path);
      var header = assembly(path, bytes);
      assemblies.add(header);
      headers.put(header.name(), bytes);
    }

    if (!Files.isDirectory(root.resolve(STORE), LinkOption.NOFOLLOW_LINKS)) {
      throw new Invalid(FORMAT, "Missing world store or unsafe directory.");
    }
    for (String directory :
        List.of(
            "plans",
            "plans/.publish",
            "components",
            "libraries",
            "history",
            "history/entries",
            "ownership",
            "jobs",
            "bindings",
            "reviews",
            "fidelity",
            "fetches",
            "manifests",
            "registry")) {
      checkManagedParent(root, root.resolve(STORE).resolve(directory));
    }
    var formats = formats(root, world.name(), assemblies, initialFormat);
    var names = Set.copyOf(assemblies.stream().map(Headers.Assembly::name).toList());
    if (!world.yields().isEmpty()) {
      if (!formats.values().iterator().next().features().contains(WorldFormat.SHARED_CLAIMS)) {
        throw new InvalidYield(
            Yields.invalidRule(
                world.yields().getFirst().loser(), "this rule requires multiple assemblies"));
      }
      try {
        Yields.checkNames(world.yields(), names);
      } catch (IllegalArgumentException invalid) {
        throw new InvalidYield(Objects.requireNonNull(invalid.getMessage()));
      }
    }
    if (paths.size() > 1
        && !formats.values().iterator().next().features().contains(WorldFormat.SHARED_CLAIMS)) {
      throw new Invalid(paths.get(1), "Expected exactly one assembly.");
    }
    if (formats.values().stream().noneMatch(format -> format.legacyHistory().isPresent())) {
      for (String legacy : List.of("history/legacy", "ownership/scope.json", "undo.pack")) {
        if (exists(root.resolve(STORE).resolve(legacy))) {
          throw new Invalid(STORE + "/" + legacy, "Missing legacy declaration.");
        }
      }
    }
    var formatFingerprint = Fingerprint.of(initialFormat);
    return assemblies.stream()
        .map(assembly ->
            new OpenedWorld(
                root,
                world,
                assembly,
                formats,
                names,
                worldBytes,
                Objects.requireNonNull(headers.get(assembly.name())),
                formatFingerprint))
        .toList();
  }

  private static void checkCompeting(Path root) throws IOException {
    for (String path : COMPETING) {
      if (present(root.resolve(path))) throw new Invalid(path, "Competing history or ownership.");
    }
  }

  /// Only old plans and ownership matter in an otherwise unrelated hidden directory.
  private static boolean oldStore(Path root) throws IOException {
    Path old = root.resolve(".ae");
    return Files.isDirectory(old, LinkOption.NOFOLLOW_LINKS)
        && (present(old.resolve("plans")) || present(old.resolve("index")));
  }

  /// A missing declaration alongside any stored evidence calls for recovery, not creation.
  private static boolean emptyStore(Path root) throws IOException {
    Path store = root.resolve(STORE);
    if (oldStore(root) || exists(root.resolve("world.lock"))) return false;
    if (Files.notExists(store, LinkOption.NOFOLLOW_LINKS)) return true;
    if (!Files.isDirectory(store, LinkOption.NOFOLLOW_LINKS)) return false;
    try (var entries = Files.list(store)) {
      return entries.findAny().isEmpty();
    } catch (UncheckedIOException failure) {
      throw failure.getCause();
    }
  }

  /// A completed conversion takes precedence over an original header, even when a checkpoint
  /// removed the converted headers. The archive cannot recover edits made after conversion.
  public static void checkOriginal(Path root) throws Invalid {
    if (!Files.isRegularFile(root.resolve("site.ae"), LinkOption.NOFOLLOW_LINKS)
        || !Files.isDirectory(root.resolve(STORE), LinkOption.NOFOLLOW_LINKS)
        || !Files.isRegularFile(root.resolve(FORMAT), LinkOption.NOFOLLOW_LINKS)
        || !Files.isRegularFile(
            root.resolve(STORE).resolve("conversion.json"), LinkOption.NOFOLLOW_LINKS)) {
      return;
    }
    checkFence(root);
    String reason =
        exists(root.resolve(WORLD))
            ? "This world is already converted. Move site.ae out of the world folder."
            : "An old checkpoint has replaced the converted design. "
                + "Restore the complete converted world from backup.";
    throw new Invalid("site.ae", reason);
  }

  /// Reject paths that would change meaning if a link were resolved before normalization.
  public static Path checkedDirectory(Path directory) throws IOException {
    Path absolute = directory.toAbsolutePath();
    if (!absolute.equals(absolute.normalize())
        || !Files.isDirectory(absolute, LinkOption.NOFOLLOW_LINKS)) {
      throw new Invalid(".", "Expected an unambiguous world directory.");
    }
    return absolute;
  }

  /// The sibling can survive a crash before marker publication or after marker removal.
  public static void checkFence(Path root) throws Invalid {
    checkActivation(root);
    checkConversionFence(root);
  }

  /// Check the store before looking for an activation decision beneath it.
  public static boolean activationPending(Path root) throws Invalid {
    checkManagedParent(root, root.resolve(STORE));
    return !Files.notExists(root.resolve(ACTIVATION), LinkOption.NOFOLLOW_LINKS);
  }

  /// Keep even a partially published world closed until settlement completes.
  public static void checkActivation(Path root) throws Invalid {
    if (activationPending(root)) {
      throw new Invalid(
          ACTIVATION, "Interrupted activation. Run ae world settle at the world root.");
    }
  }

  /// Recovery checks the other fences without admitting the interrupted layout as a world.
  public static void checkConversionFence(Path root) throws Invalid {
    String receipts = "receipts/" + MARKER;
    if (exists(root.resolve(receipts))) {
      throw new Invalid(receipts, "Interrupted operation. Run ae world recover.");
    }
    if (exists(root.resolve(MARKER))) {
      throw new Invalid(MARKER, "Interrupted operation. Run ae world recover.");
    }
    if (root.getFileName() != null) {
      Path sibling = staging(root);
      Path completed = sibling.resolveSibling(sibling.getFileName() + ".complete");
      if (exists(completed)) {
        throw new Invalid(
            completed.getFileName().toString(), "Interrupted operation. Run ae world recover.");
      }
      if (exists(sibling)) {
        throw new Invalid(
            sibling.getFileName().toString(), "Interrupted operation. Run ae world recover.");
      }
    }
  }

  /// The transaction stages outside the world on the same filesystem.
  public static Path staging(Path root) {
    return root.resolveSibling("." + root.getFileName() + MARKER);
  }

  /// Conversion needs the original identity before it can propose any destination.
  public static Headers.Original originalHeader(byte[] bytes) throws Invalid {
    String path = Language.SITE_FILE;
    try {
      return Headers.original(path, bytes);
    } catch (Headers.Refusal invalid) {
      throw new Invalid(path, invalid.finding, Objects.requireNonNull(invalid.getMessage()), bytes);
    }
  }

  /// Associate language refusals with the root header.
  private static Headers.World worldHeader(byte[] bytes) throws IOException {
    try {
      return Headers.capturedWorld(WORLD, bytes);
    } catch (Headers.Refusal invalid) {
      throw new Invalid(
          WORLD, invalid.finding, Objects.requireNonNull(invalid.getMessage()), bytes);

    } catch (IllegalArgumentException invalid) {
      throw new Invalid(WORLD, Objects.requireNonNull(invalid.getMessage()));
    }
  }

  /// Creation also checks for original sites before introducing a world around them.
  private enum Scan {
    CREATE,
    OPEN
  }

  /// Only immediate children can hold assembly headers.
  private static List<String> assemblyHeaders(Path root, Scan scan) throws IOException {
    var found = new ArrayList<String>();

    try (var entries = Files.list(root)) {
      for (Path entry : entries.sorted().toList()) {
        String name = entry.getFileName().toString();
        if (name.startsWith(".")) continue;
        if (Files.isSymbolicLink(entry)) throw new Invalid(name, "Symbolic link in world root.");
        if (!Files.isDirectory(entry)) continue;
        if (present(entry.resolve(ASSEMBLY))) {
          found.add(name + "/" + ASSEMBLY);
        }
        checkNestedWorlds(root, entry, scan);
      }
    }
    if (scan == Scan.OPEN && found.isEmpty())
      throw new Invalid(ASSEMBLY, "Missing assembly header.");

    return found;
  }

  /// Check the exact inventory without issuing a view while the activation marker is present.
  public static void checkActivationHeaders(Path root, List<String> names) throws IOException {
    checkedWorldBytes(root);
    var expected = names.stream().map(name -> name + "/" + ASSEMBLY).sorted().toList();
    if (!assemblyHeaders(root, Scan.OPEN).equals(expected)) {
      throw new Invalid(ASSEMBLY, "Assembly inventory changed during activation.");
    }
  }

  /// Reject another world while allowing designs with the same filename.
  private static void checkNestedWorlds(Path root, Path directory, Scan scan) throws IOException {
    try (var paths = Files.walk(directory)) {
      for (Path file :
          paths
              .filter(path ->
                  Files.isSymbolicLink(path)
                      || path.endsWith(WORLD)
                      || (scan == Scan.CREATE && path.endsWith("site.ae")))
              .sorted()
              .toList()) {
        String path =
            root.relativize(file).toString().replace(file.getFileSystem().getSeparator(), "/");
        if (Files.isSymbolicLink(file)) throw new Invalid(path, "Symbolic link in world.");
        if (file.endsWith("site.ae")) {
          if (Headers.declaresSite(path, read(root, path))) throw new Invalid(path, "Nested site.");
        } else if (Headers.declaresWorld(path, read(root, path))) {
          throw new Invalid(path, "Nested world.");
        }
      }
    } catch (UncheckedIOException failure) {
      throw failure.getCause();
    }
  }

  /// Match the actual directory spelling before using the name as a path segment.
  private static Headers.Assembly assembly(String path, byte[] bytes) throws IOException {
    try {
      return Headers.assemblyInDirectory(path, bytes);
    } catch (Headers.Refusal invalid) {
      throw new Invalid(path, invalid.finding, Objects.requireNonNull(invalid.getMessage()), bytes);

    } catch (IllegalArgumentException invalid) {
      throw new Invalid(path, Objects.requireNonNull(invalid.getMessage()));
    }
  }

  /// Preserve the empty store diagnosis when sampling the format before the header scan.
  private static byte[] initialFormat(Path root) throws IOException {
    checkManagedParent(root, root.resolve(STORE));
    if (Files.notExists(root.resolve(FORMAT), LinkOption.NOFOLLOW_LINKS) && emptyStore(root)) {
      throw new Invalid(
          FORMAT,
          "Missing world format. To start a new world, run ae world create in a fresh directory.");
    }
    return read(root, FORMAT);
  }

  /// A complete activation may have crossed the header scan and removed its marker.
  private static Map<String, WorldFormat> formats(
      Path root, String world, List<Headers.Assembly> assemblies, byte[] initial)
      throws IOException {
    checkManagedParent(root, root.resolve(STORE));
    if (!java.util.Arrays.equals(initial, read(root, FORMAT))) {
      throw new Invalid(FORMAT, "The world declaration changed. Reopen the world.");
    }
    try {
      return WorldFormat.readAssemblies(
          initial, world, assemblies.stream().map(Headers.Assembly::name).toList());
    } catch (IllegalArgumentException invalid) {
      throw new Invalid(FORMAT, Objects.requireNonNull(invalid.getMessage()));
    }
  }

  private static boolean exists(Path path) {
    return Files.exists(path, LinkOption.NOFOLLOW_LINKS);
  }

  /// Header files must be ordinary files at their declared paths.
  private static byte[] read(Path root, String path) throws IOException {
    Path file = root.resolve(path);
    if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
      throw new Invalid(path, "Expected a regular file.");
    }
    return SiteDirectory.readBytes(root, path);
  }
}
