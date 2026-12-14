package org.assemblyengine.engine.registry;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Modifier;
import java.lang.reflect.UndeclaredThrowableException;
import java.nio.file.Path;
import java.util.ArrayList;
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
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EditorResult;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.FindingCells;
import org.assemblyengine.engine.core.LockedComponent;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.plan.core.Conditions;
import org.assemblyengine.engine.plan.core.Reports;
import org.assemblyengine.engine.plan.core.Rules;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.registry.isolation.Api;
import org.assemblyengine.engine.registry.isolation.ComponentClassLoader;
import org.assemblyengine.engine.registry.isolation.Reach;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.SettingsDeclaration;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.PartLowerer;
import org.assemblyengine.extension.api.report.ReportContributor;
import org.assemblyengine.extension.api.rule.PositionedRule;
import org.assemblyengine.extension.api.rule.Rule;
import org.assemblyengine.sync.protocol.Registry;

/// The component registry, the step of a compile that learns which element kinds, rules, reports
/// and block families a site's `ae.lock` brings. It checks what the lock names, gives each locked
/// component a class loader of its own, calls each component once to register what it adds, and
/// gives the registrations in one order whatever order the components ran in. A read checks the
/// same files and gives the block pack data instead, loading no class.
///
/// No class of any component is loaded until the lock, every component, every library and every
/// block pack keep their rules, so a refused site runs none of its code.
public final class ComponentRegistry {
  private static final Comparator<Finding> ORDER =
      Comparator.comparing((Finding finding) -> finding.code().text(), CodePointOrder.INSTANCE)
          .thenComparing(finding -> finding.cause().text(), CodePointOrder.INSTANCE)
          .thenComparing(ComponentRegistry::path, CodePointOrder.INSTANCE)
          .thenComparing(ComponentRegistry::named, CodePointOrder.INSTANCE);
  private static final Comparator<Registration> REGISTRATION_ORDER =
      Comparator.comparing(Registration::name, CodePointOrder.INSTANCE)
          .thenComparing(Registration::component, CodePointOrder.INSTANCE);
  // The owner of a kernel finding and the segment of the kernel's role `core:base`.
  private static final Set<String> RESERVED = Set.of("kernel", "core");

  /// What a test installs to hold a load on its own thread. Nothing in production sets it, so both
  /// points do nothing.
  static volatile Latch latch = new Latch() {};

  private ComponentRegistry() {}

  /// The two points of a load where a test can hold it, called on the thread that loads.
  interface Latch {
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
    return load(site, CaptureMode.PLAN, new Session()).outcome();
  }

  /// Loads components while retaining the checked lock and jar bytes, including refusals.
  public static Inspection inspect(Path site) throws EngineIoException {
    return load(site, CaptureMode.EDITOR, new Session());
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
    if (capture.jars().isEmpty() || capture.libraries().isEmpty()) return Optional.empty();
    Lock lock;
    if (capture.lockBytes().isEmpty()) {
      lock =
          new Lock(new TreeMap<>(CodePointOrder.INSTANCE), new TreeMap<>(CodePointOrder.INSTANCE));
    } else if (Lock.inspect(capture.lockBytes().orElseThrow()).result()
        instanceof Reading.Accepted<Lock> accepted) {
      lock = accepted.value();
    } else {
      return Optional.empty();
    }
    var libraryCaptures = capture.libraries().orElseThrow();
    var verifiedLibraries = new TreeMap<String, List<String>>(CodePointOrder.INSTANCE);
    for (Fingerprint fingerprint : lock.libraries().values()) {
      String path = LockedLibraries.path(fingerprint);
      EditorResult.LibraryCapture library = libraryCaptures.get(path);
      if (library == null) return Optional.empty();
      var uses = Library.restore(fingerprint, library, lock.components().keySet());
      if (uses.isEmpty()) return Optional.empty();
      verifiedLibraries.put(path, uses.orElseThrow());
    }
    if (!verifiedLibraries.equals(libraries)
        || !libraryCaptures.keySet().equals(verifiedLibraries.keySet())) return Optional.empty();
    var names = new TreeMap<String, String>(CodePointOrder.INSTANCE);
    lock.components().forEach((name, fingerprint) -> names.put(name, fingerprint.text()));
    if (!names.equals(capture.fingerprints())) return Optional.empty();

    var jars = new LinkedHashMap<Fingerprint, byte[]>();
    capture
        .jars()
        .orElseThrow()
        .values()
        .forEach(source -> {
          byte[] bytes = source.bytes();
          jars.put(Fingerprint.of(bytes), bytes);
        });
    if (!jars.keySet().equals(Set.copyOf(lock.components().values()))) return Optional.empty();
    var findings = new ArrayList<Finding>();
    Components components = components(Path.of("."), lock, jars, findings, CaptureMode.EDITOR);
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
    var loaders = classLoaders(components.held());
    if (!(run(checked, packs.value(), libraries, libraryCaptures, loaders)
        instanceof Outcome.Done<Loaded> loaded)) return Optional.empty();
    if (!(LockedParts.read(lock.components(), jars, loaders)
        instanceof Outcome.Done<List<LockedComponent>> parts)) return Optional.empty();
    return Optional.of(new CapturedGeneration(loaded.value(), parts.value()));
  }

  /// Loads against one capture. Editor capture also records jars skipped by an earlier rule.
  private static Inspection load(Path site, CaptureMode mode, Session session)
      throws EngineIoException {
    var findings = new ArrayList<Finding>();
    var libraries = new TreeMap<String, List<String>>(CodePointOrder.INSTANCE);
    var libraryCaptures = new TreeMap<String, EditorResult.LibraryCapture>(CodePointOrder.INSTANCE);
    Generation generation = session.capture(site, findings, libraries, libraryCaptures, mode);
    Checked checked = generation.checked;
    boolean completed = false;
    try {
      latch.captured();
      Inspection result =
          finishLoad(checked, findings, libraries, libraryCaptures, session, generation);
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
      Generation generation) {
    if (!findings.isEmpty()) {
      return new Inspection(refused(findings), checked, session, generation);
    }

    // A block pack's finding also ends the load before any class is loaded.
    Outcome<Loaded> outcome =
        switch (BlockPacks.check(checked.held())) {
          case Outcome.Refused<List<Family>> refused -> refused(refused.findings());
          case Outcome.Done<List<Family>> declared ->
              run(checked, declared.value(), libraries, libraryCaptures);
        };
    return new Inspection(outcome, checked, session, generation);
  }

  /// Captured component inputs shared by editor compiles of one site.
  public static final class Session {
    private final Map<Identity, Generation> generations = new LinkedHashMap<>();
    private final List<Generation> current = new ArrayList<>();

    /// Captures current inputs and creates fresh executable registrations.
    public Inspection inspect(Path site) throws EngineIoException {
      return load(site, CaptureMode.EDITOR, this);
    }

    /// Serializes capture and selection so older captures cannot replace a newer selection.
    private synchronized Generation capture(
        Path site,
        List<Finding> findings,
        Map<String, List<String>> libraries,
        Map<String, EditorResult.LibraryCapture> libraryCaptures,
        CaptureMode mode)
        throws EngineIoException {
      Checked checked = checked(site, findings, libraries, libraryCaptures, mode);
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
      checked.jarBytes().forEach((path, bytes) -> jars.put(path, Fingerprint.of(bytes)));
      return new Identity(
          checked.lockBytes().map(Fingerprint::of), Map.copyOf(jars), checked.absentJars());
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

  /// Whether to capture jars even when a preceding component rule refused them.
  private enum CaptureMode {
    PLAN,
    EDITOR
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
    return read(site, Lock.inspect(site), Map.of());
  }

  /// A lock and jars that are not in a site yet. A class rather than a record, since the bytes are
  /// arrays that a record should not hold.
  public static final class Candidate {
    private final byte[] lock;
    private final Map<Fingerprint, byte[]> jars;

    /// Takes ownership of the bytes, which the caller must not change afterwards.
    ///
    /// @param lock the bytes of the lock
    /// @param jars the bytes of each jar, by the fingerprint the lock names it with
    public Candidate(byte[] lock, Map<Fingerprint, byte[]> jars) {
      this.lock = lock;
      this.jars = jars;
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
  /// candidate does not hold is read from the site, and the libraries are the site's own.
  ///
  /// @throws EngineIoException when reading a file of the site fails
  public static Outcome<Families> read(Path site, Candidate candidate) throws EngineIoException {
    return read(site, Lock.inspect(candidate.lock()), candidate.jars());
  }

  /// Checks the lock and the jars it names and gives the block pack data, loading no class.
  private static Outcome<Families> read(
      Path site, Lock.Inspection lock, Map<Fingerprint, byte[]> staged) throws EngineIoException {
    var findings = new ArrayList<Finding>();
    Checked checked =
        checked(site, lock, staged, findings, new TreeMap<>(), new TreeMap<>(), CaptureMode.PLAN);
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
      case Reading.Accepted<Lock> accepted -> {
        var result = new TreeMap<String, String>(CodePointOrder.INSTANCE);
        accepted
            .value()
            .components()
            .forEach((id, fingerprint) -> result.put(id, fingerprint.text()));
        yield Map.copyOf(result);
      }
      case Reading.Refused<Lock> _ -> throw new IllegalArgumentException("invalid captured lock");
    };
  }

  /// Checks the lock, each component and each library, adding findings for those that break their
  /// rules. The `uses` of each kept library goes into `libraries`, by its directory's path.
  private static Checked checked(
      Path site,
      List<Finding> findings,
      Map<String, List<String>> libraries,
      Map<String, EditorResult.LibraryCapture> libraryCaptures,
      CaptureMode mode)
      throws EngineIoException {
    return checked(site, Lock.inspect(site), Map.of(), findings, libraries, libraryCaptures, mode);
  }

  /// Checks the lock as read and the jars it names, taking the jars of `staged` from memory and
  /// every other from the site.
  private static Checked checked(
      Path site,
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
        findings.add(
            new Finding.Plain(
                Code.LOCK_FILE, refused.refusal().cause(), new Place.WholeFile(Lock.FILE)));
        return new Checked(
            new TreeMap<>(CodePointOrder.INSTANCE), captured.bytes(), Map.of(), Set.of(), Map.of());
      }
      case Reading.Accepted<Lock> read -> lock = read.value();
    }

    Components components = components(site, lock, staged, findings, mode);
    for (Map.Entry<String, Fingerprint> library : lock.libraries().entrySet()) {
      String path = LockedLibraries.path(library.getValue());
      switch (Library.check(site, library.getValue(), lock.components().keySet())) {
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

  /// The jars that kept the checks and the bytes those checks read.
  private record Components(
      SortedMap<String, Jar.Held> held, Map<String, byte[]> bytes, Set<String> absent) {}

  /// Checks each component against the rules of a component and gives those that keep them. A
  /// component gets the finding of the first rule it breaks, in the order the rules are checked:
  /// the reserved and shared last segment of its id, its jar, the API packages it must not hold,
  /// then the packages another component holds, the classes it reaches and last its parts.
  private static Components components(
      Path site,
      Lock lock,
      Map<Fingerprint, byte[]> staged,
      List<Finding> findings,
      CaptureMode mode)
      throws EngineIoException {
    var segments = new TreeMap<String, Integer>(CodePointOrder.INSTANCE);
    for (String id : lock.components().keySet()) {
      segments.merge(segment(id), 1, Integer::sum);
    }

    var held = new TreeMap<String, Jar.Held>(CodePointOrder.INSTANCE);
    var bytes = new TreeMap<String, byte[]>(CodePointOrder.INSTANCE);
    var absent = new TreeSet<String>(CodePointOrder.INSTANCE);
    var captured = new java.util.LinkedHashMap<Fingerprint, Jar.Inspection>();
    for (Map.Entry<String, Fingerprint> component : lock.components().entrySet()) {
      String id = component.getKey();
      String path = Jar.path(component.getValue());

      boolean reserved = RESERVED.contains(segment(id));
      boolean shared = known(segments, segment(id)) > 1;
      if (reserved) {
        findings.add(refusal(Cause.RESERVED_SEGMENT, path, id));
      } else if (shared) {
        findings.add(refusal(Cause.SHARED_SEGMENT, path, id));
      }
      if ((reserved || shared) && mode == CaptureMode.PLAN) {
        continue;
      }

      Fingerprint fingerprint = component.getValue();
      Jar.Inspection previous = captured.get(fingerprint);
      Jar.Inspection jarInput =
          previous == null || mode == CaptureMode.PLAN
              ? inspected(site, id, fingerprint, lock.components().keySet(), staged)
              : Jar.recheck(previous, id, fingerprint, lock.components().keySet());
      if (mode == CaptureMode.EDITOR && previous == null) {
        captured.put(fingerprint, jarInput);
      }
      if (mode == CaptureMode.EDITOR) {
        jarInput
            .bytes()
            .ifPresentOrElse(
                value -> bytes.put(jarInput.inputPath(), value),
                () -> absent.add(jarInput.inputPath()));
      }
      if (reserved || shared) {
        continue;
      }
      switch (jarInput.result()) {
        case Reading.Refused<Jar.Captured> broken ->
            findings.add(refusal(broken.refusal().cause(), path, id));
        case Reading.Accepted<Jar.Captured> accepted -> {
          Jar.Held jar = accepted.value().held();
          bytes.put(accepted.value().inputPath(), accepted.value().bytes());
          if (jar.packages().stream().anyMatch(Api.PACKAGES::contains)) {
            findings.add(refusal(Cause.SHADOWS_API, path, id));
          } else {
            held.put(id, jar);
          }
        }
      }
    }

    // A package is compared only among the components no other rule refuses, and a class is read
    // only from a jar that keeps every other rule. The parts come last, so a component that breaks
    // a rule of its classes shows that finding and a part rule never hides one. A component whose
    // parts are wrong still counts for the package it shares, since it kept every rule before them.
    var kept = new TreeMap<String, Jar.Held>(CodePointOrder.INSTANCE);
    held.forEach((id, jar) -> {
      boolean shared =
          held.entrySet().stream()
              .anyMatch(other ->
                  !other.getKey().equals(id)
                      && !Collections.disjoint(other.getValue().packages(), jar.packages()));
      if (shared) {
        findings.add(refusal(Cause.SHADOWS_COMPONENT, jar.path(), id));
        return;
      }

      Optional<Finding> finding =
          Reach.check(jar.classes())
              .map(scan -> classRefusal(scan, jar.path(), id))
              .or(() -> Jar.partRefusal(jar).map(cause -> partRefusal(cause, jar.path(), id)));
      finding.ifPresentOrElse(findings::add, () -> kept.put(id, jar));
    });

    return new Components(kept, bytes, absent);
  }

  /// Gives each component its class loader, checks each entry class, and constructs and registers
  /// each entry that keeps the entry rules. The families the block packs declared pass through to
  /// the load, and so do the libraries.
  private static Outcome<Loaded> run(
      Checked checked,
      List<Family> families,
      Map<String, List<String>> libraries,
      Map<String, EditorResult.LibraryCapture> libraryCaptures) {
    SortedMap<String, Jar.Held> held = checked.held();
    SortedMap<String, ComponentClassLoader> loaders = classLoaders(held);
    return run(checked, families, libraries, libraryCaptures, loaders);
  }

  /// Registers against the loaders owned by this captured generation.
  private static Outcome<Loaded> run(
      Checked checked,
      List<Family> families,
      Map<String, List<String>> libraries,
      Map<String, EditorResult.LibraryCapture> libraryCaptures,
      SortedMap<String, ComponentClassLoader> loaders) {
    SortedMap<String, Jar.Held> held = checked.held();

    var findings = new ArrayList<Finding>();
    SortedMap<String, Constructor<?>> entries = entries(held, loaders, findings);

    var gathered = new Gathered();
    for (Map.Entry<String, Constructor<?>> entry : entries.entrySet()) {
      String id = entry.getKey();
      gather(new Gathering(id, entry.getValue(), known(held, id)), gathered, findings);
    }

    if (!findings.isEmpty()) {
      return refused(findings);
    }

    gathered.registrations.sort(REGISTRATION_ORDER);
    return new Outcome.Done<>(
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
            libraryCaptures));
  }

  /// Checks the jar of a locked component from the bytes staged for its fingerprint when there are
  /// any, and from its place in the site otherwise.
  private static Jar.Inspection inspected(
      Path site,
      String id,
      Fingerprint fingerprint,
      Set<String> locked,
      Map<Fingerprint, byte[]> staged)
      throws EngineIoException {
    byte[] bytes = staged.get(fingerprint);
    return bytes == null
        ? Jar.inspect(site, id, fingerprint, locked)
        : Jar.inspect(bytes, id, fingerprint, locked);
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
      for (String reached : Closure.of(id, member -> known(held, member).descriptor().requires())) {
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

  /// The checked entry and its component context for one registration callback.
  private record Gathering(String id, Constructor<?> constructor, Jar.Held jar) {}

  /// Constructs one component's entry, calls its `register`, and adds what it registered to
  /// `gathered`, or its refusals to `findings`.
  private static void gather(Gathering input, Gathered gathered, List<Finding> findings) {
    var recorder = new Recorder(segment(input.id()));
    register(construct(input.constructor()), recorder);
    recorder.close();

    // A load with any finding gives no registration, so a component with a refusal adds only its
    // findings.
    if (!recorder.refused().isEmpty() || !recorder.repeatedRoles().isEmpty()) {
      var place = new Place.WholeFile(input.jar().path());
      for (Recorder.Refusal refusal : recorder.refused()) {
        findings.add(new Finding.Named(refusal.code(), refusal.cause(), place, refusal.kind()));
      }
      for (String role : recorder.repeatedRoles()) {
        findings.add(new Finding.Named(Code.ROLE, Cause.DUPLICATE, place, role));
      }
      return;
    }

    gathered.add(input.id(), recorder);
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

  private static Finding classRefusal(Reach.Refusal scan, String path, String id) {
    var place = new Place.WholeFile(path);
    return new Finding.Named(
        Code.LOCK_COMPONENT, scan.cause(), place, id, FindingCells.NONE, scan.examples());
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

  /// The last segment of a component id: the `Name` after its last `.`.
  private static String segment(String id) {
    return id.substring(id.lastIndexOf('.') + 1);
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
    private final List<Registration> registrations = new ArrayList<>();
    private final List<Conditions.Seam> seams = new ArrayList<>();
    private final List<Conditions.Support> supports = new ArrayList<>();
    private final List<Rules.Registered> rules = new ArrayList<>();
    private final List<Reports.Registered> reports = new ArrayList<>();
    private final SortedMap<String, Set<String>> roles = new TreeMap<>(CodePointOrder.INSTANCE);
    private final SortedMap<String, SettingsDeclaration> settings =
        new TreeMap<>(CodePointOrder.INSTANCE);

    /// Adds everything the recorder of component `id` accepted, which refused nothing.
    void add(String id, Recorder recorder) {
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
                kind.presentation().members()));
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
                      kind.presentation())));
    }

    /// What lowers the elements of a kind, as the component's code behind a [Guarded] proxy.
    private static Lowers guarded(Lowers lowers) {
      return switch (lowers) {
        case Lowers.Forms(Lowerer lowerer) ->
            new Lowers.Forms(Guarded.over(Lowerer.class, lowerer, "lowerer"));
        case Lowers.Parts(PartLowerer lowerer) ->
            new Lowers.Parts(Guarded.over(PartLowerer.class, lowerer, "part lowerer"));
        case Lowers.DataOnly dataOnly -> dataOnly;
      };
    }
  }
}
