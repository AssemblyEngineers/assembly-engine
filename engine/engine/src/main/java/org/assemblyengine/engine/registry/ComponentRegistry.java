package org.assemblyengine.engine.registry;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Modifier;
import java.lang.reflect.UndeclaredThrowableException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Supplier;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.DataFingerprints;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.ComponentCompatibility;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.SocketFacts;
import org.assemblyengine.engine.layout.WorldFormat;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.plan.core.Conditions;
import org.assemblyengine.engine.plan.core.Reports;
import org.assemblyengine.engine.plan.core.Rules;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.reference.BoundCalculations;
import org.assemblyengine.engine.registry.ComponentArchives.CaptureMode;
import org.assemblyengine.engine.registry.isolation.ComponentClassLoader;
import org.assemblyengine.engine.schema.ReferencePlaceShape;
import org.assemblyengine.engine.solve.Guarded;
import org.assemblyengine.engine.solve.LockedComponent;
import org.assemblyengine.engine.solve.Sockets;
import org.assemblyengine.engine.store.RegistryFiles;
import org.assemblyengine.extension.api.Aspect;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.ReferencePlace;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.SettingsDeclaration;
import org.assemblyengine.extension.api.TakeOutDeclaration;
import org.assemblyengine.extension.api.ValueDeclarations;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.PartLowerer;
import org.assemblyengine.extension.api.report.ReportContributor;
import org.assemblyengine.extension.api.rule.PositionedRule;
import org.assemblyengine.extension.api.rule.Rule;
import org.assemblyengine.sync.protocol.Registry;
import org.jspecify.annotations.Nullable;

/// The component registry, the step of a compile that learns which element kinds, rules, reports
/// and block families a site's `ae.lock` brings. It checks what the lock names, gives each locked
/// component a class loader of its own, calls each component once to register what it adds, and
/// gives the registrations in one order whatever order the components ran in. A read checks the
/// same files and gives the block pack data instead, loading no class.
///
/// No class of any component is loaded until the lock, every component, every library and every
/// block pack keep their rules, so a refused site runs none of its code.
public final class ComponentRegistry {
  // The first patch with explicit element requirements and open-name warnings.
  private static final long FIELD_NAMES_PATCH = 33;
  private static final long FIELD_ASPECTS_PATCH = 34;
  private static final long SOCKETS_PATCH = 38;
  private static final long SOCKET_CHOICES_PATCH = 41;

  private static final Comparator<Finding> ORDER =
      Comparator.comparing((Finding finding) -> finding.code().text(), CodePointOrder.INSTANCE)
          .thenComparing(
              finding -> finding instanceof Finding.Named named && named.releaseRefusal())
          .thenComparing(
              finding ->
                  finding instanceof Finding.Named named && named.releaseRefusal()
                      ? ""
                      : finding.cause().text(),
              CodePointOrder.INSTANCE)
          .thenComparing(
              finding ->
                  finding instanceof Finding.Named named && named.releaseRefusal()
                      ? ""
                      : path(finding),
              CodePointOrder.INSTANCE)
          .thenComparing(ComponentRegistry::named, CodePointOrder.INSTANCE);
  private static final Comparator<Registration> REGISTRATION_ORDER =
      Comparator.comparing(Registration::name, CodePointOrder.INSTANCE)
          .thenComparing(Registration::component, CodePointOrder.INSTANCE);

  /// What a test installs to hold a load on its own thread. Nothing in production sets it.
  static volatile Latch latch = new Latch() {};

  private ComponentRegistry() {}

  /// Points of a load where a test can hold it, called on the thread that loads.
  interface Latch {
    /// Called after resolving a compatibility input and before reading its bytes.
    default void readingArchive(Path path) {}

    /// Called before verifying retained inputs.
    default void verifying() {}

    /// Called before running a fresh retained registration.
    default void registering() {}

    /// Called once the load holds its captured inputs and before it runs any component code.
    default void captured() {}

    /// Called before an inspection releases the captured inputs it holds.
    default void closing() {}
  }

  /// Loads the components and libraries a site directory locks.
  ///
  /// An unchecked exception or an error from a component's code ends the load unchanged, and a
  /// checked exception from an entry's constructor or its `register` ends it as the cause of an
  /// [UndeclaredThrowableException].
  ///
  /// @throws EngineIoException when reading a file of the site fails
  public static Outcome<Loaded> load(Path site) throws EngineIoException {
    return load(RegistryFiles.original(site), CaptureMode.PLAN, new Session()).outcome();
  }

  /// Load the components named by the world's lock only after all archives and libraries agree.
  public static Outcome<Loaded> load(WorldView layout) throws EngineIoException {
    return load(RegistryFiles.of(layout), CaptureMode.PLAN, new Session()).outcome();
  }

  /// Check the world lock's archives and release constraints without loading classes or libraries.
  public static ComponentCompatibility compatibility(WorldView layout, Fingerprint expected)
      throws EngineIoException {
    return compatibility(RegistryFiles.of(layout), expected);
  }

  /// Bind the registry checks to the bytes the client saw, even when the lock changes mid-read.
  static ComponentCompatibility compatibility(RegistryFiles files, Fingerprint expected)
      throws EngineIoException {
    var captured = Lock.inspect(files);
    var mismatch = mismatch(files, captured, expected);
    if (mismatch.isPresent()) return mismatch.orElseThrow();
    Lock lock = ((Reading.Accepted<Lock>) captured.result()).value();
    var findings = new ArrayList<Finding>();
    ComponentArchives.Checked archives;
    try {
      archives =
          ComponentArchives.check(files, lock, Map.of(), findings, CaptureMode.COMPATIBILITY);
    } catch (EngineIoException failure) {
      var changed = mismatch(files, Lock.inspect(files), expected);
      if (changed.isPresent()) return changed.orElseThrow();
      throw failure;
    }
    latch.captured();
    var changed = mismatch(files, Lock.inspect(files), expected);
    if (changed.isPresent()) return changed.orElseThrow();
    var refusals =
        findings.stream()
            .filter(finding -> finding instanceof Finding.Named named && named.releaseRefusal())
            .sorted(ORDER)
            .toList();
    if (!refusals.isEmpty()) return new ComponentCompatibility.Refused(refusals);
    return new ComponentCompatibility.Compatible(blocked(archives, findings));
  }

  /// An absent file differs from a lock that could not be read or was not a regular file.
  private static Optional<ComponentCompatibility> mismatch(
      RegistryFiles files, Lock.Inspection captured, Fingerprint expected) {
    var bytes = captured.bytes();
    if (bytes.isPresent() && !Fingerprint.of(bytes.orElseThrow()).equals(expected)) {
      return Optional.of(new ComponentCompatibility.Changed());
    }
    if (captured.result() instanceof Reading.Refused<Lock> refused) {
      return Optional.of(
          new ComponentCompatibility.Unavailable(Optional.of(lockRefusal(files, refused))));
    }
    if (bytes.isEmpty()) {
      return Optional.of(
          Files.notExists(files.root().resolve(files.lock()), LinkOption.NOFOLLOW_LINKS)
              ? new ComponentCompatibility.Changed()
              : new ComponentCompatibility.Unavailable(Optional.empty()));
    }
    return Optional.empty();
  }

  /// Walk reverse edges once. Each dependent keeps its immediate requirement and the original
  /// archive finding, including the action that can unblock the whole chain.
  private static List<ComponentCompatibility.Blocked> blocked(
      ComponentArchives.Checked archives, List<Finding> findings) {
    var blocked = new TreeMap<String, ComponentCompatibility.Blocked>(CodePointOrder.INSTANCE);
    for (var finding : findings) {
      String id = named(finding);
      blocked.put(id, new ComponentCompatibility.Blocked(id, Optional.empty(), finding));
    }
    var dependents = new TreeMap<String, List<String>>(CodePointOrder.INSTANCE);
    archives
        .held()
        .forEach((id, jar) -> {
          for (String required : jar.descriptor().requires()) {
            dependents.computeIfAbsent(required, key -> new ArrayList<>()).add(id);
          }
        });
    var pending = new ArrayDeque<>(blocked.keySet());
    while (!pending.isEmpty()) {
      String required = pending.removeFirst();
      var finding = known(blocked, required).finding();
      for (String id : dependents.getOrDefault(required, List.of())) {
        if (blocked.containsKey(id)) continue;
        blocked.put(id, new ComponentCompatibility.Blocked(id, Optional.of(required), finding));
        pending.addLast(id);
      }
    }
    return List.copyOf(blocked.values());
  }

  /// Loads components while retaining the checked lock and jar bytes, including refusals.
  public static Inspection inspect(Path site) throws EngineIoException {
    return load(RegistryFiles.original(site), CaptureMode.EDITOR, new Session());
  }

  /// The registrations and authoring parts built with one set of component loaders.
  public record CapturedGeneration(Loaded loaded, List<LockedComponent> parts) {
    /// Keeps the part list immutable.
    public CapturedGeneration {
      parts = List.copyOf(parts);
    }
  }

  /// Reconstructs a fresh isolated generation solely from retained lock and jar bytes.
  public static Optional<CapturedGeneration> capturedGeneration(
      EditorResult.RegisteredLoad capture, Map<String, List<String>> libraries)
      throws EngineIoException {
    return checkedGeneration(capture, libraries).flatMap(Supplier::get);
  }

  /// Checks the archive inputs once. Each invocation builds a new loader graph and runs the engine
  /// registrations in it, since a lowerer and its static fields can carry state.
  public static Optional<Supplier<Optional<CapturedGeneration>>> checkedGeneration(
      EditorResult.RegisteredLoad capture, Map<String, List<String>> libraries)
      throws EngineIoException {
    latch.verifying();
    Optional<RetainedInputs> verified = RetainedInputs.verify(capture, libraries);
    if (verified.isEmpty()) return Optional.empty();
    RetainedInputs inputs = verified.orElseThrow();
    Lock lock = inputs.lock();
    var findings = new ArrayList<Finding>();
    ComponentArchives.Checked components =
        ComponentArchives.check(inputs.files(), lock, inputs.jars(), findings, CaptureMode.EDITOR);
    if (!findings.isEmpty()) return Optional.empty();
    if (!(BlockPacks.check(components.held()) instanceof Outcome.Done<List<Family>> packs))
      return Optional.empty();

    var checked =
        new Checked(
            components.held(),
            capture.lockBytes(),
            components.bytes(),
            components.absent(),
            lock.components());
    if (!(LockedParts.checked(lock.components(), inputs.jars(), inputs.files()::jar)
        instanceof Outcome.Done<LockedParts.Parts> parts)) return Optional.empty();
    return Optional.of(() -> {
      latch.registering();
      var loaders = classLoaders(checked.held());
      if (!(run(
              checked,
              packs.value(),
              libraries,
              capture.libraries().orElseThrow(),
              loaders,
              List.of(WorldFormat.PUBLISHED_VALUES))
          instanceof Outcome.Done<Loaded> loaded)) return Optional.empty();
      return Optional.of(
          new CapturedGeneration(
              loaded.value(), parts.value().bind(loaders, loaded.value().sockets())));
    });
  }

  /// The last guarded check reads the lock and each named archive again, without running component
  /// code. Each link must still name its captured source and supply the fingerprint locked for that
  /// path. Another retained source can have the right bytes for a different component.
  public static boolean matchesSite(RegistryFiles files, EditorResult.RegisteredLoad capture)
      throws EngineIoException {
    var current = Lock.inspect(files);
    if (!Arrays.equals(current.bytes().orElse(null), capture.lockBytes().orElse(null))
        || !(current.result() instanceof Reading.Accepted<Lock> accepted)
        || capture.jars().isEmpty()) return false;
    var jars = capture.jars().orElseThrow();
    var fingerprints = Set.copyOf(accepted.value().components().values());
    if (jars.size() != fingerprints.size()) return false;
    for (var fingerprint : fingerprints) {
      var source = ArchiveSource.read(files.root(), files.jar(fingerprint));
      var retained = jars.get(source.inputPath());
      if (retained == null || source.bytes().isEmpty()) return false;
      byte[] bytes = source.bytes().orElseThrow();
      if (!retained.sameBytes(bytes) || !fingerprint.equals(DataFingerprints.of(bytes)))
        return false;
    }
    return !files.features().contains(WorldFormat.PUBLISHED_VALUES)
        || matchesLibraries(files, accepted.value(), capture);
  }

  /// A descriptor alone cannot prove that the library files still match the locked inventory.
  private static boolean matchesLibraries(
      RegistryFiles files, Lock lock, EditorResult.RegisteredLoad capture)
      throws EngineIoException {
    var retained = capture.libraries().orElseThrow();
    var libraries = Set.copyOf(lock.libraries().values());
    if (retained.size() != libraries.size()) return false;
    for (var fingerprint : libraries) {
      var prior = retained.get(files.library(fingerprint));
      if (prior == null
          || !(Library.check(files, fingerprint, lock.components().keySet())
              instanceof Reading.Accepted<Library.Kept> checked)) return false;
      var current = checked.value();
      if (!prior.descriptor().sameBytes(current.descriptor())
          || prior.manifest().size() != current.manifest().size()
          || current.manifest().entrySet().stream()
              .anyMatch(
                  entry -> !entry.getValue().text().equals(prior.manifest().get(entry.getKey()))))
        return false;
    }
    return true;
  }

  /// The retained archive bytes are used only when the lock and capture describe the same inputs.
  private record RetainedInputs(Lock lock, Map<Fingerprint, byte[]> jars, RegistryFiles files) {
    /// The exact captured archive set must agree with the lock before registration can run.
    private static Optional<RetainedInputs> verify(
        EditorResult.RegisteredLoad capture, Map<String, List<String>> libraries) {
      if (capture.jars().isEmpty() || capture.libraries().isEmpty()) return Optional.empty();
      Optional<Lock> parsed = retainedLock(capture);
      if (parsed.isEmpty()) return Optional.empty();
      Lock lock = parsed.orElseThrow();
      var files = namespace(capture);
      if (!sameLibraries(files, lock, capture.libraries().orElseThrow(), libraries)
          || !fingerprintTexts(lock).equals(capture.fingerprints())) return Optional.empty();

      // Capture paths may name external links. Lock identity comes from the archive bytes.
      var jars = new LinkedHashMap<Fingerprint, byte[]>();
      for (var entry : capture.jars().orElseThrow().entrySet()) {
        byte[] bytes = entry.getValue().bytes();
        var fingerprint = DataFingerprints.of(bytes);
        if (files.store().equals(".ae-world") && !files.jar(fingerprint).equals(entry.getKey()))
          return Optional.empty();
        jars.put(fingerprint, bytes);
      }
      if (!jars.keySet().equals(Set.copyOf(lock.components().values()))) return Optional.empty();
      return Optional.of(new RetainedInputs(lock, jars, files));
    }

    /// A retained generation has no disk root. Its names determine the store used for diagnostics
    /// and for checking the complete library inventory against the lock.
    private static RegistryFiles namespace(EditorResult.RegisteredLoad capture) {
      boolean world =
          capture.libraries().orElseThrow().keySet().stream()
                  .anyMatch(path -> path.startsWith(".ae-world/libraries/"))
              || capture.jars().orElseThrow().keySet().stream()
                  .anyMatch(path -> path.startsWith(".ae-world/components/"));
      return world
          ? new RegistryFiles(Path.of("."), "world.lock", ".ae-world")
          : RegistryFiles.original(Path.of("."));
    }

    /// An absent lock describes an empty site, as it would in an ordinary load.
    private static Optional<Lock> retainedLock(EditorResult.RegisteredLoad capture) {
      Optional<byte[]> bytes = capture.lockBytes();
      if (bytes.isEmpty()) {
        return Optional.of(
            new Lock(
                new TreeMap<>(CodePointOrder.INSTANCE), new TreeMap<>(CodePointOrder.INSTANCE)));
      }
      return switch (Lock.inspect(bytes.orElseThrow()).result()) {
        case Reading.Accepted<Lock> accepted -> Optional.of(accepted.value());
        case Reading.Refused<Lock> _ -> Optional.empty();
      };
    }

    /// Verify the descriptors and uses against the lock, including the absence of surplus paths.
    private static boolean sameLibraries(
        RegistryFiles files,
        Lock lock,
        Map<String, EditorResult.LibraryCapture> captured,
        Map<String, List<String>> libraries) {
      var verified = new TreeMap<String, List<String>>(CodePointOrder.INSTANCE);
      for (Fingerprint fingerprint : lock.libraries().values()) {
        String path = files.library(fingerprint);
        EditorResult.LibraryCapture library = captured.get(path);
        if (library == null) return false;
        var uses = Library.restore(fingerprint, library, lock.components().keySet());
        if (uses.isEmpty()) return false;
        verified.put(path, uses.orElseThrow());
      }
      return verified.equals(libraries) && captured.keySet().equals(verified.keySet());
    }
  }

  /// Loads against one capture. Editor capture also records jars skipped by an earlier rule.
  private static Inspection load(RegistryFiles files, CaptureMode mode, Session session)
      throws EngineIoException {
    var findings = new ArrayList<Finding>();
    var libraries = new TreeMap<String, List<String>>(CodePointOrder.INSTANCE);
    var libraryCaptures = new TreeMap<String, EditorResult.LibraryCapture>(CodePointOrder.INSTANCE);
    Generation generation = session.capture(files, findings, libraries, libraryCaptures, mode);
    Checked checked = generation.checked;
    boolean completed = false;
    try {
      latch.captured();
      Inspection result =
          finishLoad(checked, findings, libraries, libraryCaptures, session, generation, files);
      completed = true;
      return result;
    } finally {
      if (!completed) session.release(generation);
    }
  }

  /// Runs fresh executable registrations after the captured inputs pass their checks.
  private static Inspection finishLoad(
      Checked checked,
      List<Finding> findings,
      Map<String, List<String>> libraries,
      Map<String, EditorResult.LibraryCapture> libraryCaptures,
      Session session,
      Generation generation,
      RegistryFiles files) {
    if (!findings.isEmpty()) {
      return new Inspection(refused(findings), checked, session, generation);
    }

    // A block pack's finding also ends the load before any class is loaded.
    Outcome<Loaded> outcome =
        switch (BlockPacks.check(checked.held())) {
          case Outcome.Refused<List<Family>> refused -> refused(refused.findings());
          case Outcome.Done<List<Family>> declared ->
              run(
                  checked,
                  declared.value(),
                  libraries,
                  libraryCaptures,
                  classLoaders(checked.held()),
                  files.features());
        };
    return new Inspection(outcome, checked, session, generation);
  }

  /// Captured component inputs shared by editor compiles of one site.
  public static final class Session {
    private final Map<Identity, Generation> generations = new LinkedHashMap<>();
    private final List<Generation> current = new ArrayList<>();

    /// Captures current inputs and creates fresh executable registrations.
    public Inspection inspect(Path site) throws EngineIoException {
      return load(RegistryFiles.original(site), CaptureMode.EDITOR, this);
    }

    /// Capture the lock and world-relative paths the editor will use for this compile.
    public Inspection inspect(WorldView layout) throws EngineIoException {
      return load(RegistryFiles.of(layout), CaptureMode.EDITOR, this);
    }

    /// Serializes capture and selection so older captures cannot replace a newer selection.
    private synchronized Generation capture(
        RegistryFiles files,
        List<Finding> findings,
        Map<String, List<String>> libraries,
        Map<String, EditorResult.LibraryCapture> libraryCaptures,
        CaptureMode mode)
        throws EngineIoException {
      Checked checked = checked(files, findings, libraries, libraryCaptures, mode);
      Identity identity = Identity.of(checked);
      Generation selected = generations.computeIfAbsent(identity, _ -> new Generation(checked));
      List<Generation> previous = List.copyOf(current);
      current.clear();
      current.add(selected);
      selected.users++;
      previous.forEach(this::retire);
      return selected;
    }

    private synchronized void release(Generation generation) {
      generation.users--;
      retire(generation);
    }

    private void retire(Generation generation) {
      if (!current.contains(generation) && generation.users == 0) {
        generations.remove(Identity.of(generation.checked));
      }
    }
  }

  /// Fingerprints and paths distinguish captured bytes and absence.
  private record Identity(
      Optional<Fingerprint> lock, Map<String, Fingerprint> jars, Set<String> absent) {
    private Identity {
      jars = Map.copyOf(jars);
      absent = Set.copyOf(absent);
    }

    /// Identifies the exact input paths, bytes and absences in a capture.
    private static Identity of(Checked checked) {
      var jars = new TreeMap<String, Fingerprint>(CodePointOrder.INSTANCE);
      checked.jarBytes().forEach((path, bytes) -> jars.put(path, DataFingerprints.of(bytes)));
      return new Identity(
          checked.lockBytes().map(DataFingerprints::of), Map.copyOf(jars), checked.absentJars());
    }
  }

  /// Shared immutable capture and the number of active compiles retaining it.
  private static final class Generation {
    private final Checked checked;
    private int users;

    private Generation(Checked checked) {
      this.checked = checked;
    }
  }

  /// A load's outcome and its exact lock and jar inputs.
  public static final class Inspection implements AutoCloseable {
    private final Outcome<Loaded> outcome;
    private final Checked checked;
    private final Session session;
    private final Generation generation;
    private boolean closed;

    /// Retains the outcome and ownership of the capture used to produce it.
    private Inspection(
        Outcome<Loaded> outcome, Checked checked, Session session, Generation generation) {
      this.outcome = outcome;
      this.checked = checked;
      this.session = session;
      this.generation = generation;
    }

    /// Releases this compile's ownership of its captured generation.
    @Override
    public synchronized void close() {
      if (!closed) {
        latch.closing();
        session.release(generation);
      }
      closed = true;
    }

    /// The load's ordinary outcome.
    public Outcome<Loaded> outcome() {
      return outcome;
    }

    /// The checked lock bytes, or absence.
    public Optional<byte[]> lockBytes() {
      return checked.lockBytes().map(byte[]::clone);
    }

    /// The checked jar bytes by input path.
    public Map<String, byte[]> jarBytes() {
      return copyBytes(checked.jarBytes());
    }

    /// The paths of named jars that were absent.
    public Set<String> absentJars() {
      return checked.absentJars();
    }

    private static Map<String, byte[]> copyBytes(Map<String, byte[]> source) {
      var copy = new TreeMap<String, byte[]>(CodePointOrder.INSTANCE);
      source.forEach((path, bytes) -> copy.put(path, bytes.clone()));
      return Collections.unmodifiableMap(copy);
    }
  }

  /// Reads the block pack data of a site directory: the same checks as a load, and then no class
  /// loaded and no component code run.
  ///
  /// @throws EngineIoException when reading a file of the site fails
  public static Outcome<Families> read(Path site) throws EngineIoException {
    var files = RegistryFiles.original(site);
    return read(files, Lock.inspect(files), Map.of());
  }

  /// Read only the world lock's checked block packs without loading extension classes.
  public static Outcome<Families> read(WorldView layout) throws EngineIoException {
    var files = RegistryFiles.of(layout);
    return read(files, Lock.inspect(files), Map.of());
  }

  /// Show both ways to supply the same group of components.
  public static String replacementCommands(Set<String> ids) {
    var sorted = new TreeSet<String>(CodePointOrder.INSTANCE);
    sorted.addAll(ids);
    return Compatibility.commands(sorted);
  }

  /// A lock and jars that are not in a site yet. A class rather than a record, since the bytes are
  /// arrays that a record should not hold.
  public static final class Candidate {
    private final byte[] lock;
    private final Map<Fingerprint, byte[]> jars;
    private final Map<String, ComponentVersion> releases;

    /// Takes ownership of the bytes, which the caller must not change afterwards.
    ///
    /// @param lock the bytes of the lock
    /// @param jars the bytes of each jar, by the fingerprint the lock names it with
    public Candidate(byte[] lock, Map<Fingerprint, byte[]> jars) {
      this(lock, jars, Map.of());
    }

    /// Index labels are evidence to compare with the manifest, never a substitute for it.
    public Candidate(
        byte[] lock, Map<Fingerprint, byte[]> jars, Map<String, ComponentVersion> releases) {
      this.lock = lock;
      this.jars = jars;
      this.releases = Map.copyOf(releases);
    }

    byte[] lock() {
      return lock;
    }

    Map<Fingerprint, byte[]> jars() {
      return jars;
    }
  }

  /// Reads the block pack data of the site as [#read(Path)] does, with the lock and jars of a
  /// candidate in place of the site's own lock and of the files at the jars' places. A jar the
  /// candidate does not hold is read from the site. The libraries are the site's own, except that
  /// one a candidate jar carries is judged from the jar while the site has no directory for it.
  ///
  /// @throws EngineIoException when reading a file of the site fails
  public static Outcome<Families> read(Path site, Candidate candidate) throws EngineIoException {
    return read(
        RegistryFiles.original(site),
        Lock.inspect(candidate.lock()),
        candidate.jars(),
        candidate.releases);
  }

  /// Check staged components against the same world store that will receive their lock.
  public static Outcome<Families> read(WorldView layout, Candidate candidate)
      throws EngineIoException {
    return read(
        RegistryFiles.of(layout),
        Lock.inspect(candidate.lock()),
        candidate.jars(),
        candidate.releases);
  }

  /// The library each of the jars in memory carries, by the fingerprint a lock would name it with.
  private static Map<Fingerprint, CarriedLibrary> carried(Map<Fingerprint, byte[]> staged) {
    var carried = new LinkedHashMap<Fingerprint, CarriedLibrary>();
    staged
        .values()
        .forEach(jar ->
            CarriedLibrary.of(jar)
                .ifPresent(library -> carried.put(library.fingerprint(), library)));
    return carried;
  }

  /// Checks the lock and the jars it names and gives the block pack data, loading no class.
  private static Outcome<Families> read(
      RegistryFiles files, Lock.Inspection lock, Map<Fingerprint, byte[]> staged)
      throws EngineIoException {
    return read(files, lock, staged, Map.of());
  }

  /// Compare signed labels only against the checked outer archives of this proposal.
  private static Outcome<Families> read(
      RegistryFiles files,
      Lock.Inspection lock,
      Map<Fingerprint, byte[]> staged,
      Map<String, ComponentVersion> releases)
      throws EngineIoException {
    var findings = new ArrayList<Finding>();
    Checked checked =
        checked(files, lock, staged, findings, new TreeMap<>(), new TreeMap<>(), CaptureMode.PLAN);
    Compatibility.publication(checked.held(), releases, findings);
    if (!findings.isEmpty()) {
      return refused(findings);
    }

    return switch (BlockPacks.check(checked.held())) {
      case Outcome.Refused<List<Family>> refused -> refused(refused.findings());
      case Outcome.Done<List<Family>> declared ->
          new Outcome.Done<>(new Families(declared.value()));
    };
  }

  /// Checks the `merge` of each family against the registry dump a plan names, which a load and a
  /// read do not have. A family whose block the dump does not list is not checked.
  ///
  /// @param families the families a load gave
  /// @param dump the registry dump
  /// @return the findings of `AE5380`, ordered as a load's are, empty when every `merge` holds
  public static List<Finding> checkMerges(List<Family> families, Registry dump) {
    var findings = new ArrayList<Finding>();
    for (Family family : families) {
      Registry.Family block = dump.blocks().get(family.block());
      if (family.merge().isEmpty() || block == null) {
        continue;
      }

      var causes = new TreeSet<Cause>();
      if (block.traits().blockEntity()) {
        causes.add(Cause.BLOCK_ENTITY);
      }

      for (String property : family.merge()) {
        List<String> values = block.states().properties().get(property);
        if (values == null) {
          causes.add(Cause.UNKNOWN_PROPERTY);
        } else if (!(values.size() == 2 && values.containsAll(List.of("true", "false")))) {
          causes.add(Cause.NOT_BOOLEAN);
        }
      }

      for (Cause cause : causes) {
        findings.add(
            new Finding.Named(
                Code.PLAN_MERGE,
                cause,
                new Place.WholeFile(family.origin().jar()),
                family.block()));
      }
    }

    findings.sort(ORDER);
    return List.copyOf(findings);
  }

  /// The checked component jars and the bytes of the lock that named them.
  private record Checked(
      SortedMap<String, Jar.Held> held,
      Optional<byte[]> lockBytes,
      Map<String, byte[]> jarBytes,
      Set<String> absentJars,
      Map<String, Fingerprint> fingerprints) {}

  /// Parses captured lock bytes without reading the site or loading a component.
  public static Map<String, String> capturedComponents(byte[] bytes) {
    return switch (Lock.inspect(bytes).result()) {
      case Reading.Accepted<Lock> accepted -> Map.copyOf(fingerprintTexts(accepted.value()));
      case Reading.Refused<Lock> _ -> throw new IllegalArgumentException("invalid captured lock");
    };
  }

  private static Map<String, String> fingerprintTexts(Lock lock) {
    var texts = new TreeMap<String, String>(CodePointOrder.INSTANCE);
    lock.components().forEach((id, fingerprint) -> texts.put(id, fingerprint.text()));
    return texts;
  }

  /// Checks the lock, each component and each library, adding findings for those that break their
  /// rules. The `uses` of each kept library goes into `libraries`, by its directory's path.
  private static Checked checked(
      RegistryFiles files,
      List<Finding> findings,
      Map<String, List<String>> libraries,
      Map<String, EditorResult.LibraryCapture> libraryCaptures,
      CaptureMode mode)
      throws EngineIoException {
    return checked(
        files, Lock.inspect(files), Map.of(), findings, libraries, libraryCaptures, mode);
  }

  /// Checks the lock as read and the jars it names, taking the jars of `staged` from memory and
  /// every other from the site.
  private static Checked checked(
      RegistryFiles files,
      Lock.Inspection captured,
      Map<Fingerprint, byte[]> staged,
      List<Finding> findings,
      Map<String, List<String>> libraries,
      Map<String, EditorResult.LibraryCapture> libraryCaptures,
      CaptureMode mode)
      throws EngineIoException {
    Lock lock;
    switch (captured.result()) {
      case Reading.Refused<Lock> refused -> {
        findings.add(lockRefusal(files, refused));
        return new Checked(
            new TreeMap<>(CodePointOrder.INSTANCE), captured.bytes(), Map.of(), Set.of(), Map.of());
      }
      case Reading.Accepted<Lock> read -> lock = read.value();
    }

    ComponentArchives.Checked components =
        ComponentArchives.check(files, lock, staged, findings, mode);
    Map<Fingerprint, CarriedLibrary> carried = carried(staged);
    Set<String> ids = lock.components().keySet();
    for (Map.Entry<String, Fingerprint> library : lock.libraries().entrySet()) {
      String path = files.library(library.getValue());
      CarriedLibrary memory = carried.get(library.getValue());
      Reading<Library.Kept> judged =
          memory == null
              ? Library.check(files, library.getValue(), ids)
              : Library.check(files, library.getValue(), ids, memory);
      switch (judged) {
        case Reading.Refused<Library.Kept> refused ->
            findings.add(
                new Finding.Named(
                    Code.LOCK_LIBRARY,
                    refused.refusal().cause(),
                    new Place.WholeFile(path),
                    library.getKey()));
        case Reading.Accepted<Library.Kept> kept -> {
          libraries.put(path, kept.value().uses());
          var manifest = new TreeMap<String, String>(CodePointOrder.INSTANCE);
          kept.value().manifest().forEach((name, digest) -> manifest.put(name, digest.text()));
          libraryCaptures.put(
              path, new EditorResult.LibraryCapture(manifest, kept.value().descriptor()));
        }
      }
    }

    return new Checked(
        components.held(),
        captured.bytes(),
        components.bytes(),
        components.absent(),
        lock.components());
  }

  /// A bad lock is a whole-file finding for both registration and the saved-input request.
  private static Finding lockRefusal(RegistryFiles files, Reading.Refused<Lock> refused) {
    return new Finding.Plain(
        Code.LOCK_FILE, refused.refusal().cause(), new Place.WholeFile(files.lock()));
  }

  /// Gives each component its class loader, checks each entry class, and constructs and registers
  /// each entry that keeps the entry rules. The families the block packs declared pass through to
  /// the load, and so do the libraries.
  private static Outcome<Loaded> run(
      Checked checked,
      List<Family> families,
      Map<String, List<String>> libraries,
      Map<String, EditorResult.LibraryCapture> libraryCaptures,
      SortedMap<String, ComponentClassLoader> loaders,
      List<String> features) {
    SortedMap<String, Jar.Held> held = checked.held();
    var findings = new ArrayList<Finding>();
    var gathered = registerBatch(held, checked.fingerprints(), loaders, findings);
    if (!findings.isEmpty()) return new Outcome.Refused<>(findings);
    if (!features.contains(WorldFormat.PUBLISHED_VALUES)) gathered.checkPublishedValues(findings);
    if (!findings.isEmpty()) return refused(findings);
    gathered.registrations.sort(REGISTRATION_ORDER);
    var loaded =
        new Loaded(
            gathered.registrations,
            List.copyOf(held.keySet()),
            families,
            new Conditions(gathered.seams, gathered.supports),
            gathered.rules,
            gathered.reports,
            gathered.roles,
            gathered.settings,
            libraries,
            checked.lockBytes(),
            checked.jarBytes(),
            Optional.of(checked.fingerprints()),
            libraryCaptures,
            gathered.takeOuts,
            requirements(held),
            Optional.of(gathered.checkedAspects()),
            new SocketFacts.Batch(Optional.of(gathered.sockets.facts())));
    gathered.sockets.publish();
    return new Outcome.Done<>(loaded);
  }

  /// The same complete batch supplies both a load and a fresh isolated calculation. Collect every
  /// callback before binding calculations so even a later provider can affect the replay.
  private static Gathered registerBatch(
      SortedMap<String, Jar.Held> held,
      Map<String, Fingerprint> fingerprints,
      SortedMap<String, ComponentClassLoader> loaders,
      List<Finding> findings) {
    var gathered = new Gathered(held, fingerprints);
    entries(held, loaders, findings)
        .forEach((id, constructor) ->
            gathered.recorders.put(id, record(id, constructor, gathered.sockets)));
    var socketFindings = new ArrayList<Finding>();
    if (!gathered.sockets.isEmpty() || gathered.recorders.values().stream().anyMatch(Recorder::usesSocketChoices)) {
      var sources = new TreeMap<String, Sockets.Source>(CodePointOrder.INSTANCE);
      held.forEach((id, jar) ->
          sources.put(
              id,
              new Sockets.Source(
                  id,
                  jar.path(),
                  jar.descriptor().requires(),
                  jar.descriptor().exports(),
                  known(loaders, id),
                  known(fingerprints, id),
                  jar.compatibility().release(),
                  false)));
      socketFindings.addAll(gathered.sockets.check(sources));
      if (socketFindings.isEmpty()) {
        gathered.recorders.forEach((id, recorder) -> {
          if (recorder.usesSocketChoices() && known(held, id).descriptor().patch() >= SOCKET_CHOICES_PATCH) {
            recorder.resolve(known(sources, id), socketFindings);
          }
        });
      }
    }
    gathered.recorders.forEach((id, recorder) -> gather(id, recorder, gathered, findings));
    if (findings.isEmpty() && socketFindings.isEmpty()) gathered.checkReferences(findings);
    findings.sort(ORDER);
    // Socket conflicts are ordered by owner, name and word, independent of the jar paths.
    findings.addAll(socketFindings);
    if (findings.isEmpty()) {
      findings.addAll(
          AspectChecks.check(held, gathered.aspects, gathered.registrations, gathered.settings));
    }
    return gathered;
  }

  /// Keep only the reach of each component for replay. A solver can ask about another component's
  /// design only when its own requirements lead there.
  private static Map<String, List<String>> requirements(SortedMap<String, Jar.Held> held) {
    var result = new TreeMap<String, List<String>>(CodePointOrder.INSTANCE);
    held.forEach((id, _) -> result.put(id, List.copyOf(closure(held, id))));
    return result;
  }

  static Set<String> closure(SortedMap<String, Jar.Held> held, String id) {
    return Closure.of(id, member -> known(held, member).descriptor().requires());
  }

  /// A publisher may implement another component's value only through its declared dependencies.
  static boolean valueReach(Registration registration, Set<String> reach) {
    var values = registration.values();
    var allowed = new TreeSet<String>(CodePointOrder.INSTANCE);
    allowed.addAll(reach);
    allowed.add(registration.component());
    return values.publications().stream().allMatch(p -> allowed.contains(p.key().component()))
        && values.reads().stream().allMatch(key -> allowed.contains(key.component()));
  }

  /// Gives each component a class loader over its jar, and lets it see the packages that the
  /// components in its closure export. Each component has one loader, so a component that two
  /// chains lead to is reached through the same loader by both.
  static SortedMap<String, ComponentClassLoader> classLoaders(SortedMap<String, Jar.Held> held) {
    var loaders = new TreeMap<String, ComponentClassLoader>(CodePointOrder.INSTANCE);
    held.forEach((id, jar) -> loaders.put(id, new ComponentClassLoader(id, jar.classes())));

    held.forEach((id, jar) -> {
      ComponentClassLoader loader = known(loaders, id);
      // The lock holds only ids it names by this point, so every step finds its component.
      for (String reached : closure(held, id)) {
        ComponentClassLoader exporter = known(loaders, reached);
        for (String pkg : known(held, reached).descriptor().exports()) {
          loader.exportedBy(pkg, exporter);
        }
      }
    });

    return loaders;
  }

  /// The public no-argument constructor of each component's entry class, by component id. A
  /// component whose entry class is not a usable entry adds a finding and no constructor.
  private static SortedMap<String, Constructor<?>> entries(
      SortedMap<String, Jar.Held> held,
      SortedMap<String, ComponentClassLoader> loaders,
      List<Finding> findings) {
    var entries = new TreeMap<String, Constructor<?>>(CodePointOrder.INSTANCE);
    held.forEach((id, jar) -> {
      entry(jar.descriptor().entry(), known(loaders, id))
          .ifPresentOrElse(
              constructor -> entries.put(id, constructor),
              () -> findings.add(refusal(Cause.INVALID_ENTRY, jar.path(), id)));
    });

    return entries;
  }

  /// Add one component's registrations or its refusals.
  private static void gather(
      String id, Recorder recorder, Gathered gathered, List<Finding> findings) {
    var jar = known(gathered.held, id);
    // A load with any finding gives no registration, so a component with a refusal adds only its
    // findings.
    if (!recorder.refused().isEmpty() || !recorder.repeatedRoles().isEmpty()) {
      var place = new Place.WholeFile(jar.path());
      for (Recorder.Refusal refusal : recorder.refused()) {
        findings.add(new Finding.Named(refusal.code(), refusal.cause(), place, refusal.kind()));
      }
      for (String role : recorder.repeatedRoles()) {
        findings.add(new Finding.Named(Code.ROLE, Cause.DUPLICATE, place, role));
      }
      return;
    }

    // The archive level is checked before class loading. Only the completed registration can
    // tell whether an otherwise valid declaration used a newer API than its jar claims.
    long patch = jar.descriptor().patch();
    if ((patch < FIELD_NAMES_PATCH && recorder.usesFieldNames())
        || (patch < FIELD_ASPECTS_PATCH && recorder.usesFieldAspects())
        || (patch < SOCKETS_PATCH && recorder.usesSockets())
        || (patch < SOCKET_CHOICES_PATCH && recorder.usesSocketChoices())) {
      findings.add(refusal(Cause.UNSUPPORTED_API, jar.path(), id));
      return;
    }
    gathered.add(id, recorder);
  }

  /// Each registration gets its own recorder, including an isolated calculation's registration.
  private static Recorder record(String id, Constructor<?> constructor, Sockets sockets) {
    var recorder = new Recorder(id, sockets);
    try {
      register(construct(constructor), recorder);
    } catch (Sockets.EarlyRead failure) {
      // The view already recorded the refusal, including the socket that was read.
      if (!recorder.usesSockets()) throw failure;
    }
    recorder.close();
    return recorder;
  }

  /// Bind only the verified class bytes and the declared input tree. Neither an earlier calculation
  /// nor the solver can leave mutable component state for this invocation.
  private record IsolatedCalculation(
      SortedMap<String, Jar.Held> held,
      Map<String, Fingerprint> fingerprints,
      boolean withSockets,
      String owner,
      String kind,
      String identity,
      List<ReferencePlace.Path> inputs)
      implements BoundCalculations.Isolated {
    /// Recreate the declaring entry with fresh loaders, including its providers when needed.
    @Override
    public Optional<ReferencePlace.Bound> calculate(ReferencePlace.Projection design) {
      var recorder = replay();
      if (recorder == null) return Optional.empty();
      if (!recorder.refused().isEmpty() || !recorder.repeatedRoles().isEmpty())
        return Optional.empty();
      var registered = recorder.accepted().get(kind);
      if (registered == null || registered.referencePlace().isEmpty()) return Optional.empty();
      var place = registered.referencePlace().orElseThrow();
      if (!identity.equals(place.implementation()) || !inputs.equals(place.inputs()))
        return Optional.empty();
      return place.calculation().calculate(design);
    }

    /// A provider requires the opener, so following only the opener's requirements would lose
    /// offers. Loads without sockets still run just the declaring component.
    private @Nullable Recorder replay() {
      var loaders = classLoaders(held);
      if (!withSockets) {
        var constructor =
            entry(known(held, owner).descriptor().entry(), known(loaders, owner)).orElseThrow();
        var sockets = new Sockets();
        var recorder = record(owner, constructor, sockets);
        return sockets.isEmpty() ? recorder : null;
      }
      var findings = new ArrayList<Finding>();
      var gathered = registerBatch(held, fingerprints, loaders, findings);
      if (!findings.isEmpty()) return null;
      gathered.sockets.publish();
      return known(gathered.recorders, owner);
    }
  }

  /// Loads a component's entry class without initializing it, and gives its public constructor that
  /// takes no argument when the class is a public, concrete class that implements `Component`.
  private static Optional<Constructor<?>> entry(String name, ComponentClassLoader loader) {
    Class<?> entry;
    try {
      entry = Class.forName(name, false, loader);
    } catch (ClassNotFoundException e) {
      // The jar holds the class, in a package no other loader serves, so its own loader always
      // finds it.
      throw new EngineFault("entry-class-found", name + ": " + e.getMessage(), e);
    }

    int modifiers = entry.getModifiers();
    if (!Modifier.isPublic(modifiers)
        || Modifier.isAbstract(modifiers)
        || entry.isInterface()
        || !Component.class.isAssignableFrom(entry)) {
      return Optional.empty();
    }

    for (Constructor<?> constructor : entry.getConstructors()) {
      if (constructor.getParameterCount() == 0) {
        return Optional.of(constructor);
      }
    }
    return Optional.empty();
  }

  /// Constructs an entry, which also initializes its class. An unchecked exception or an error from
  /// the constructor propagates unchanged, and a checked one as the cause of an
  /// [UndeclaredThrowableException].
  private static Component construct(Constructor<?> constructor) {
    try {
      return (Component) constructor.newInstance();
    } catch (InvocationTargetException e) {
      throw thrown(e);
    } catch (InstantiationException | IllegalAccessException e) {
      // An entry is a concrete public class with a public constructor.
      throw new EngineFault(
          "entry-constructible", constructor.getDeclaringClass().getName() + ": " + e, e);
    }
  }

  /// Calls an entry's `register` through a [Guarded] proxy, so that a checked exception the class
  /// file throws although `register` declares none ends the load as the cause of an
  /// [UndeclaredThrowableException], while an unchecked one or an error propagates unchanged.
  private static void register(Component entry, Recorder recorder) {
    Guarded.over(Component.class, entry, "component").register(recorder);
  }

  /// What a load ends with when a component's constructor threw: an unchecked exception unchanged,
  /// an error rethrown here unchanged, and a checked exception as the cause of an
  /// [UndeclaredThrowableException].
  private static RuntimeException thrown(InvocationTargetException e) {
    Throwable thrown = e.getCause();
    if (thrown instanceof RuntimeException unchecked) {
      return unchecked;
    }
    if (thrown instanceof Error error) {
      throw error;
    }
    return new UndeclaredThrowableException(thrown);
  }

  /// The finding of a component refused for a cause, placed at its jar and naming its id.
  static Finding refusal(Cause cause, String path, String id) {
    return new Finding.Named(Code.LOCK_COMPONENT, cause, new Place.WholeFile(path), id);
  }

  /// The finding of a component whose parts are not as its `component.json` declares them, placed
  /// at its jar and naming its id.
  static Finding partRefusal(Cause cause, String path, String id) {
    return new Finding.Named(Code.LOCK_PART, cause, new Place.WholeFile(path), id);
  }

  /// The proxy of a rule. A rule that is a `PositionedRule` gets a proxy that is one too, so the
  /// plan reaches its `problems` through the proxy.
  private static Rule guardedRule(Rule rule) {
    return rule instanceof PositionedRule positioned
        ? Guarded.over(PositionedRule.class, positioned, "rule")
        : Guarded.over(Rule.class, rule, "rule");
  }

  /// The value of a key the load put in a map itself, which is always there.
  static <V> V known(Map<String, V> map, String key) {
    V value = map.get(key);
    if (value == null) {
      throw new EngineFault("component-known", key);
    }

    return value;
  }

  /// A refused load, with its findings ordered by code, then cause, then place, then named part.
  static <T> Outcome.Refused<T> refused(List<Finding> findings) {
    var sorted = new ArrayList<>(findings);
    sorted.sort(ORDER);
    return new Outcome.Refused<>(sorted);
  }

  /// The path a finding is placed at; every finding of a load is placed at a whole file.
  private static String path(Finding finding) {
    return switch (finding.place()) {
      case Place.WholeFile file -> file.path();
      case Place.Position position -> position.path();
      case Place.None _ -> "";
    };
  }

  /// The part a finding names, or empty when it names none.
  private static String named(Finding finding) {
    return switch (finding) {
      case Finding.Named named -> named.name();
      case Finding.Plain _ -> "";
    };
  }

  /// What the components of one load registered, in the order they ran.
  private static final class Gathered {
    private final SortedMap<String, Jar.Held> held;
    private final Map<String, Fingerprint> fingerprints;
    private final Sockets sockets = new Sockets();
    private final Map<String, Recorder> recorders = new TreeMap<>(CodePointOrder.INSTANCE);
    private final List<Registration> registrations = new ArrayList<>();
    private final Map<String, List<Aspect>> aspects = new TreeMap<>(CodePointOrder.INSTANCE);
    private final List<Conditions.Seam> seams = new ArrayList<>();
    private final List<Conditions.Support> supports = new ArrayList<>();
    private final List<Rules.Registered> rules = new ArrayList<>();
    private final List<Reports.Registered> reports = new ArrayList<>();
    private final SortedMap<String, Set<String>> roles = new TreeMap<>(CodePointOrder.INSTANCE);
    private final SortedMap<String, SettingsDeclaration> settings =
        new TreeMap<>(CodePointOrder.INSTANCE);
    private final SortedMap<String, TakeOutDeclaration> takeOuts =
        new TreeMap<>(CodePointOrder.INSTANCE);

    Gathered(SortedMap<String, Jar.Held> held, Map<String, Fingerprint> fingerprints) {
      this.held = held;
      this.fingerprints = Map.copyOf(fingerprints);
    }

    /// Check references only after every component has registered its declarations.
    void checkReferences(List<Finding> findings) {
      for (var registration : registrations) {
        var reach = closure(held, registration.component());
        boolean invalidPlace =
            registration.referencePlace().isPresent() && !fits(registration, reach);
        if (invalidPlace || !valueReach(registration, reach)) {
          var refusal =
              new Recorder.Refusal(
                  invalidPlace ? Cause.INVALID_PEER_PLACE : Cause.INVALID_VALUE_DECLARATION,
                  registration.name());
          var path = known(held, registration.component()).path();
          findings.add(
              new Finding.Named(
                  refusal.code(), refusal.cause(), new Place.WholeFile(path), refusal.kind()));
        }
      }
    }

    /// A world without published values cannot accept a kind that declares them.
    void checkPublishedValues(List<Finding> findings) {
      for (var registration : registrations) {
        if (!registration.values().equals(ValueDeclarations.none())) {
          var path = known(held, registration.component()).path();
          findings.add(
              new Finding.Named(
                  Code.MEMBER_SHAPE,
                  Cause.INVALID_VALUE_DECLARATION,
                  new Place.WholeFile(path),
                  registration.name()));
        }
      }
    }

    /// Keep unclaimed definitions and the direct edges used to check every claim.
    EditorResult.Aspects checkedAspects() {
      var definitions = new TreeMap<String, List<EditorResult.Claim>>(CodePointOrder.INSTANCE);
      aspects
          .values()
          .forEach(declared ->
              declared.forEach(aspect ->
                  definitions.put(EditorResult.Aspects.label(aspect.id()), new ArrayList<>())));
      for (var kind : registrations) {
        for (var id : kind.aspects()) {
          known(definitions, EditorResult.Aspects.label(id))
              .add(new EditorResult.Claim(kind.component(), kind.name()));
        }
      }
      var requires = new TreeMap<String, List<String>>(CodePointOrder.INSTANCE);
      held.forEach((id, jar) -> requires.put(id, jar.descriptor().requires()));
      return new EditorResult.Aspects(definitions, requires);
    }

    /// Keep the callback in the component loader private to the registration. Only its fresh
    /// counterpart can compute a place, including in a worker sharing this generation's parts.
    private ReferencePlace isolate(String owner, String kind, ReferencePlace place) {
      return new ReferencePlace(
          place.implementation(),
          place.inputs(),
          new IsolatedCalculation(
              held,
              fingerprints,
              !sockets.isEmpty(),
              owner,
              kind,
              place.implementation(),
              place.inputs()));
    }

    /// Forward paths are checked only after all components have registered.
    boolean fits(Registration root, Set<String> reach) {
      var place = root.referencePlace().orElseThrow();
      return ReferencePlaceShape.fits(
          root.component(),
          place.implementation(),
          place.inputs(),
          reach,
          fields(root),
          target ->
              registrations.stream()
                  .filter(kind ->
                      kind.component().equals(target.component())
                          && kind.name().equals(target.kind()))
                  .map(Gathered::fields)
                  .findFirst(),
          component ->
              settings.containsKey(component)
                  ? fields(known(settings, component).members())
                  : List.of());
    }

    /// A part's host is an implicit design reference, supplied by the same rule as binding.
    private static List<ReferencePlaceShape.Field> fields(Registration registration) {
      var fields = fields(registration.members());
      if (!registration.isPartKind()) return fields;
      var effective = new ArrayList<>(fields);
      effective.add(
          new ReferencePlaceShape.Field(
              Lowers.Parts.HOST, Member.Type.ELEMENT.name(), false, List.of()));
      return List.copyOf(effective);
    }

    /// Keep the field types and optionality needed to check every branch.
    private static List<ReferencePlaceShape.Field> fields(List<Member> members) {
      return members.stream()
          .map(member ->
              new ReferencePlaceShape.Field(
                  member.name().text(),
                  member.type().name(),
                  member.presence() == Member.Presence.OPTIONAL,
                  fields(member.fields())))
          .toList();
    }

    /// Adds everything the recorder of component `id` accepted, which refused nothing.
    void add(String id, Recorder recorder) {
      aspects.put(id, recorder.aspects());
      for (Recorder.Seam seam : recorder.seams()) {
        seams.add(
            new Conditions.Seam(
                id, seam.kind(), new TreeSet<>(seam.kinds()), new TreeSet<>(seam.blocks())));
      }

      for (Recorder.Support support : recorder.supports()) {
        supports.add(
            new Conditions.Support(
                id,
                support.kind(),
                support.role(),
                Registry.Direction.valueOf(support.side().name()),
                new TreeSet<>(support.blocks()),
                support.sturdy()));
      }

      // A rule is declared for a kind the component registered with `elementKind`, and a
      // component with no refusal had that kind accepted.
      for (Recorder.Declared rule : recorder.rules()) {
        Recorder.Kind kind = known(recorder.accepted(), rule.kind());
        rules.add(
            new Rules.Registered(
                id,
                rule.kind(),
                rule.name(),
                rule.margin(),
                guardedRule(rule.rule()),
                kind.members(),
                kind.reads(),
                kind.presentation().members(),
                rule.finished()));
      }

      // A contributor is declared for a kind the component registered with a lowerer, as a rule
      // is.
      for (Recorder.Contributor contributor : recorder.contributors()) {
        Recorder.Kind kind = known(recorder.accepted(), contributor.kind());
        reports.add(
            new Reports.Registered(
                id,
                contributor.kind(),
                contributor.name(),
                Guarded.over(ReportContributor.class, contributor.contributor(), "contributor"),
                kind.members(),
                kind.reads(),
                kind.presentation().members()));
      }

      recorder.group().ifPresent(group -> settings.put(id, group));
      recorder.declaredTakeOut().ifPresent(takeOut -> takeOuts.put(id, takeOut));

      var componentRoles = new TreeMap<String, Role>(CodePointOrder.INSTANCE);
      recorder.roles().values().forEach(role -> componentRoles.put(role.name().text(), role));
      if (!componentRoles.isEmpty()) {
        var names = new TreeSet<String>(CodePointOrder.INSTANCE);
        names.addAll(componentRoles.keySet());
        roles.put(id, names);
      }

      recorder
          .accepted()
          .forEach((name, kind) ->
              registrations.add(
                  new Registration(
                      name,
                      id,
                      kind.members(),
                      kind.features(),
                      kind.reads(),
                      guarded(kind.lowers()),
                      componentRoles,
                      kind.presentation(),
                      kind.place(),
                      kind.referencePlace().map(place -> isolate(id, name, place)),
                      recorder.nestedBlocks(name),
                      kind.aspects(),
                      kind.values())));
    }

    /// What lowers the elements of a kind, as the component's code behind a [Guarded] proxy.
    private static Lowers guarded(Lowers lowers) {
      return switch (lowers) {
        case Lowers.Forms forms ->
            new Lowers.Forms(
                Guarded.over(Lowerer.class, forms.lowerer(), "lowerer"),
                forms.requiresEmptyForms());
        case Lowers.Parts(PartLowerer lowerer) ->
            new Lowers.Parts(Guarded.over(PartLowerer.class, lowerer, "part lowerer"));
        case Lowers.DataOnly dataOnly -> dataOnly;
      };
    }
  }
}
