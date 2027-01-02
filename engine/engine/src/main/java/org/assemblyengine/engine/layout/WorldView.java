package org.assemblyengine.engine.layout;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.extension.api.space.Box;
import org.jspecify.annotations.Nullable;

/// Immutable identities and paths shared by readers. Only a validated WorldLayout authorizes
/// construction of an Engine.
public abstract class WorldView {
  private static final String STORE = ".ae-world";
  private final Class<? extends WorldView> sourceType;
  private final Path root;
  private final String world;
  private final List<String> uses;
  private final ElementScope scope;
  private final String dimension;
  private final Box bounds;
  private final WorldFormat format;
  private final @Nullable Origin origin;

  /// The converted identity remains part of world history even after its assembly is removed.
  public record Origin(ElementScope scope, WorldFormat declaration) {}

  /// Keep the validated identities together so paths and selectors share a single scope.
  protected WorldView(
      Path root,
      String world,
      List<String> uses,
      String assembly,
      String dimension,
      Box bounds,
      WorldFormat format) {
    this(root, world, uses, assembly, dimension, bounds, Map.of(assembly, format));
  }

  /// Keep historical scope separate from the design paths of the selected assembly.
  protected WorldView(
      Path root,
      String world,
      List<String> uses,
      String assembly,
      String dimension,
      Box bounds,
      Map<String, WorldFormat> formats) {
    this.sourceType = getClass();
    this.root = root;
    this.world = world;
    this.uses = List.copyOf(uses);
    this.scope = ElementScope.of(assembly);
    this.dimension = dimension;
    this.bounds = bounds;
    this.format = java.util.Objects.requireNonNull(formats.get(assembly));
    this.origin = convertedOrigin(formats);
  }

  /// The converted assembly may be absent from the current design.
  private static @Nullable Origin convertedOrigin(Map<String, WorldFormat> formats) {
    for (var entry : formats.entrySet()) {
      if (entry.getValue().legacyHistory().isPresent()) {
        return new Origin(ElementScope.of(entry.getKey()), entry.getValue());
      }
    }
    return null;
  }

  /// Publish an already opened view without rereading the headers.
  protected WorldView(WorldView opened) {
    sourceType = opened.getClass();
    root = opened.root;
    world = opened.world;
    uses = opened.uses;
    scope = opened.scope;
    dimension = opened.dimension;
    bounds = opened.bounds;
    format = opened.format;
    origin = opened.origin;
  }

  /// Only the opener and a direct copy of its immutable fields carry the opener's identity. Copying
  /// a public layout cannot extend its authority to a caller's subclass.
  protected static boolean issuedBy(WorldView view, Class<? extends WorldView> opener) {
    return view.sourceType == opener;
  }

  /// A missing fingerprint is a recorded gap in the evidence. A plan absent from the map had no
  /// original directory.
  public record LegacyHistory(
      long receipts,
      long acceptances,
      Optional<String> manifest,
      String archive,
      Map<String, LegacyPlan> plans) {
    /// Keep the declared plan fingerprints independent of subsequent filesystem changes.
    public LegacyHistory {
      plans = Map.copyOf(plans);
    }
  }

  /// A recorded plan directory, with no fingerprint when its manifest was already missing.
  public record LegacyPlan(Optional<String> manifest) {}

  /// Refuses with the offending world-relative path before a caller opens any store for writing.
  public static sealed class Invalid extends IOException
      permits NoWorld, UnknownAssembly, InvalidYield {
    private static final long serialVersionUID = 1L;
    private final String path;
    private final transient @Nullable Finding finding;
    private final transient byte @Nullable [] source;

    /// Associate a refusal with its offending path.
    public Invalid(String path, String reason) {
      super(reason);
      this.path = path;
      this.finding = null;
      this.source = null;
    }

    /// Opening a header can refuse a language finding before a compile is available.
    public Invalid(String path, Finding finding) {
      super(finding.message());
      this.path = path;
      this.finding = finding;
      this.source = null;
    }

    /// Retain the bytes that actually failed. A later read might show a different header.
    public Invalid(String path, Finding finding, String reason, byte[] source) {
      super(reason);
      this.path = path;
      this.finding = finding;
      this.source = source.clone();
    }

    /// The offending header as read by the opener, when available.
    public Optional<byte[]> source() {
      return source == null ? Optional.empty() : Optional.of(source.clone());
    }

    /// The header diagnostic, when the language supplied one.
    public Optional<Finding> finding() {
      return Optional.ofNullable(finding);
    }

    /// The path that refused the open.
    public String path() {
      return path;
    }
  }

  /// The requested name belongs in the diagnostic for the person, but not in the log.
  public static final class UnknownAssembly extends Invalid {
    private static final long serialVersionUID = 1L;

    /// Identify the missing assembly in the world header.
    public UnknownAssembly(String assembly) {
      super("world.ae", "The world has no assembly named " + assembly + ". Run ae world inspect.");
    }
  }

  /// A yield diagnostic can name private assembly declarations from the world header.
  public static final class InvalidYield extends Invalid {
    private static final long serialVersionUID = 1L;

    /// Keep the full reason for the command output only.
    public InvalidYield(String reason) {
      super("world.ae", reason);
    }
  }

  /// No folder from the one that was asked about upward holds a world. It is a type of its own so
  /// that a caller can tell a person how to start one, while programs keep reading the same reason.
  public static final class NoWorld extends Invalid {
    private static final long serialVersionUID = 1L;

    /// Names the header that was looked for.
    public NoWorld(String header) {
      super(header, "No enclosing world header.");
    }
  }

  /// Verify each existing parent before creating a store directory or opening a lock. A missing
  /// child is safe to create, but a link to an existing or missing target must never be followed.
  public static void checkManagedParent(Path root, Path directory) throws Invalid {
    Path relative = root.relativize(directory);
    if (!relative.startsWith(STORE)) return;
    Path current = root;
    for (Path part : relative) {
      current = current.resolve(part);
      if (Files.isSymbolicLink(current)) {
        String shown =
            root.relativize(current).toString().replace(root.getFileSystem().getSeparator(), "/");
        throw new Invalid(shown, "Symbolic link in world store.");
      }
    }
  }

  /// Recheck the selected publication directory when a previously opened world is used again.
  public static void checkPublication(Path root, Path directory) throws EngineIoException {
    try {
      checkManagedParent(root, directory);
    } catch (Invalid invalid) {
      throw new EngineIoException(invalid.path(), "checking the publication directory", invalid);
    }
  }

  /// Absolute root of the world.
  public final Path root() {
    return root;
  }

  /// World name used for protection publication.
  public final String world() {
    return world;
  }

  /// Components declared by the world in source order.
  public final List<String> uses() {
    return uses;
  }

  /// Required features are fixed by the validated world declaration.
  public final List<String> features() {
    return format.features();
  }

  /// The selected assembly's name.
  public final String assembly() {
    return scope.assembly();
  }

  /// The assembly's dimension resource ID.
  public final String dimension() {
    return dimension;
  }

  /// Inclusive limits for this assembly.
  public final Box bounds() {
    return bounds;
  }

  /// Directory containing the assembly's designs and data.
  public final Path assemblyRoot() {
    return root.resolve(assembly());
  }

  /// Directory containing world evidence and components.
  public final Path store() {
    return root.resolve(STORE);
  }

  /// Component and library lock path, whether or not the lock exists.
  public final Path lock() {
    return root.resolve("world.lock");
  }

  /// Element identity rules for this assembly.
  public final ElementScope scope() {
    return scope;
  }

  /// Whether the world declares a legacy boundary.
  public final boolean legacy() {
    return format.legacyHistory().isPresent();
  }

  /// The validated declaration alone. Each history reader verifies its own evidence.
  public final Optional<LegacyHistory> legacyHistory() {
    return format.legacyHistory();
  }

  /// The original declaration belongs to history, independently of the open design.
  public final Optional<Origin> origin() {
    return Optional.ofNullable(origin);
  }

  /// The immutable history belongs to the world even when a sibling opens it.
  public final Optional<LegacyHistory> historyPrefix() {
    return origin().flatMap(value -> value.declaration().legacyHistory());
  }

  /// Logical to visible assembly-relative paths for a relocated design.
  public final Map<String, String> designPaths() {
    return format.designPaths();
  }

  /// Map an extension's logical file to the actual assembly design, including relocated names.
  public final String designPath(String local) {
    return assembly() + "/" + designPaths().getOrDefault(local, local);
  }
}
