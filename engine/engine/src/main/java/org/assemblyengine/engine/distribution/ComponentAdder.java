package org.assemblyengine.engine.distribution;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.command.ComponentSource;
import org.assemblyengine.engine.command.ComponentsAdded;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.FindingCells;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.registry.CarriedLibrary;
import org.assemblyengine.engine.registry.ComponentRegistry;
import org.assemblyengine.engine.registry.ComponentVersion;
import org.assemblyengine.engine.registry.Families;
import org.assemblyengine.engine.registry.JarDeclaration;
import org.assemblyengine.engine.registry.SiteLock;
import org.assemblyengine.engine.store.FileDurability;
import org.assemblyengine.engine.store.RegistryFiles;
import org.jspecify.annotations.Nullable;

/// Adds components to a site's lock, from the signed index a distribution file names or from jars
/// on disk, each with the library its jar carries, locked under the component's id. A run takes the
/// lock of the site's components, reads `ae.lock`, decides which components to add and fetches and
/// checks every jar, checks that the lock to be loads with no finding it does not give now, and,
/// for a component whose library the run carries, no finding of what its jar or library holds, and
/// only then stores the jars, the libraries and `ae.lock`, so that a run that refuses or fails
/// leaves the site as it was, apart from whole jars and libraries it stored under their
/// fingerprints. The files of a library's directory are the author's once they are there, and no
/// run changes them. A library's entry changes only when a run replaces the component whose locked
/// jar carries that library. A signature says who published a jar and not that it is safe, so every
/// jar still goes through the checks the registry makes before it loads a class. Nothing here loads
/// a class of a component.
public final class ComponentAdder {
  /// How long a read of the host waits for a byte before the run ends.
  public static final Duration READ_TIMEOUT = Duration.ofMinutes(2);

  private static final int INDEX_LIMIT = 1_048_576;
  // How a load finds a library directory that no longer has the files it was stored with.
  private static final Set<Cause> EDITED = EnumSet.of(Cause.FINGERPRINT_MISMATCH, Cause.NOT_A_FILE);
  // The causes that are of a component's id, of the lock or of another component, and not of what
  // its jar or library holds. Refusing them for a finding the site already gives would keep it from
  // getting a library it lacks. Every other cause refuses, so a new one does until it is listed
  // here.
  private static final Map<Code, Set<Cause>> OF_THE_SITE =
      Map.of(
          Code.LOCK_COMPONENT,
          EnumSet.of(
              Cause.MISSING,
              Cause.RESERVED_SEGMENT,
              Cause.SHADOWS_COMPONENT,
              Cause.SHARED_SEGMENT,
              Cause.UNKNOWN_REQUIREMENT),
          Code.BLOCK_PACK_FAMILY,
          EnumSet.of(Cause.ASYMMETRIC_TRANSITION, Cause.SHARED_FAMILY));

  private final Path site;
  private final @Nullable WorldView layout;
  private final RegistryFiles files;
  private final Duration readTimeout;
  private final FileDurability durability;

  /// An adder on the site directory whose reads of a host wait at most `readTimeout` for a byte.
  public ComponentAdder(Path site, Duration readTimeout) {
    this(site, readTimeout, FileDurability.SYSTEM);
  }

  /// An adder whose forces go through `durability`, so a test can stop a run before any of them.
  ComponentAdder(Path site, Duration readTimeout, FileDurability durability) {
    this.site = site;
    layout = null;
    files = RegistryFiles.original(site);
    this.readTimeout = readTimeout;
    this.durability = durability;
  }

  /// Resolve the local distribution and jars from the world root, and publish its lock last.
  public ComponentAdder(WorldView layout, Duration readTimeout) {
    this.site = layout.root();
    this.layout = layout;
    files = RegistryFiles.of(layout);
    this.readTimeout = readTimeout;
    durability = FileDurability.SYSTEM;
  }

  /// Adds what the source names, or refuses with the findings that say why and changes nothing.
  ///
  /// @throws EngineIoException when a file cannot be read or written or the host cannot be reached
  public Outcome<ComponentsAdded> add(ComponentSource source) throws EngineIoException {
    try (var _ = ComponentsLock.take(files)) {
      return switch (layout == null ? SiteLock.read(site) : SiteLock.read(layout)) {
        case Outcome.Refused<SiteLock.Present> refused -> refused.refusedAs();
        case Outcome.Done<SiteLock.Present> present -> run(source, present.value());
      };
    }
  }

  /// Ends a run at the first step that refuses, carrying its finding to the end of the run.
  private static final class Ended extends RuntimeException {
    private static final long serialVersionUID = 1L;

    private final transient Finding finding;

    Ended(Finding finding) {
      super(finding.message());
      this.finding = finding;
    }

    Finding finding() {
      return finding;
    }
  }

  /// A component to fetch and the jar the index lists for the version chosen.
  private record Wanted(String id, ComponentVersion version, ComponentIndex.Listed listed) {}

  /// Decides what the source adds to the lock that was read, and commits it, or ends with the
  /// finding of the first step that refuses.
  private Outcome<ComponentsAdded> run(ComponentSource source, SiteLock.Present present)
      throws EngineIoException {
    var additions = new Additions(present.components(), present.libraries());
    try {
      switch (source) {
        case ComponentSource.Index index -> additions = fromIndex(index, present);
        case ComponentSource.Files files -> fromFiles(files, additions);
      }
      return commit(present, additions);
    } catch (Ended ended) {
      return new Outcome.Refused<>(List.of(ended.finding()));
    }
  }

  // The central form

  /// Reads the distribution file and the signed index it names, chooses the version of the
  /// component and walks the components it requires.
  private Additions fromIndex(ComponentSource.Index request, SiteLock.Present present)
      throws EngineIoException {
    DistributionFile distribution = distribution(request.distribution());
    var host = new IndexHost(distribution.index(), readTimeout);
    ComponentIndex index = signedIndex(host, distribution);

    return new Selection(request, present, host, index).resolve();
  }

  /// Only a version conflict can change a choice. Integrity failures stop the entire request.
  private final class Selection {
    private final ComponentSource.Index request;
    private final SiteLock.Present present;
    private final IndexHost host;
    private final ComponentIndex index;
    private final TreeSet<String> roots = new TreeSet<>(CodePointOrder.INSTANCE);
    private final LinkedHashMap<String, Wanted> selected = new LinkedHashMap<>();
    private final Map<Wanted, byte[]> bytes = new LinkedHashMap<>();
    private final Map<Wanted, JarDeclaration> declarations = new LinkedHashMap<>();
    private final Set<Wanted> unchanged = new LinkedHashSet<>();
    private final Map<Wanted, String> unavailable = new LinkedHashMap<>();
    private boolean constrained;

    /// All choices in one run share one signed index and the same initial lock.
    Selection(
        ComponentSource.Index request,
        SiteLock.Present present,
        IndexHost host,
        ComponentIndex index) {
      this.request = request;
      this.present = present;
      this.host = host;
      this.index = index;
      roots.addAll(request.ids());
    }

    /// Rebuild the candidate from the surviving prefix after backtracking. Dependencies of an
    /// abandoned release must not leak into either the lock or the list of stored libraries.
    Additions resolve() throws EngineIoException {
      constrained = lockedMinimum();
      Optional<Finding> highest = Optional.empty();
      while (true) {
        if (constrained
            && !selected.isEmpty()
            && unavailable.containsKey(selected.lastEntry().getValue())) {
          Finding missing = missing(selected.lastEntry().getValue());
          if (highest.isEmpty()) highest = Optional.of(missing);
          if (!advance()) throw new Ended(exhausted(highest.orElseThrow()));
          continue;
        }
        Optional<String> next = next();
        if (next.isPresent()) {
          choose(first(next.get()));
          continue;
        }
        Additions additions = proposal();
        List<Finding> conflicts =
            refusing(SiteLock.text(additions.lock(), additions.libraries()), additions);
        if (conflicts.isEmpty() || conflicts.stream().anyMatch(Selection::fatal)) {
          if (!additions.changed() && additions.carried().isEmpty() && !conflicts.isEmpty()) {
            throw new Ended(conflicts.getFirst());
          }
          return additions;
        }
        if (highest.isEmpty()) highest = Optional.of(conflicts.getFirst());
        if (!advance()) throw new Ended(exhausted(highest.orElseThrow()));
      }
    }

    /// A retained consumer can constrain a requested provider even when the provider's own
    /// descriptor is legacy. Unrelated locked minima do not change the search order.
    private boolean lockedMinimum() throws EngineIoException {
      for (var entry : present.components().entrySet()) {
        if (roots.contains(entry.getKey())) continue;
        var declaration = SiteStore.held(files, entry.getValue()).flatMap(JarDeclaration::read);
        if (declaration.isPresent()
            && declaration.get().minimumVersions().keySet().stream().anyMatch(roots::contains)) {
          return true;
        }
      }
      return false;
    }

    /// A publication error has no edge and must stop the search.
    private static boolean fatal(Finding finding) {
      return !(finding instanceof Finding.Named named
          && named.releaseRefusal()
          && !named.provider().isEmpty());
    }

    /// Requested ids come first. Recompute the remaining frontier after each selection, so cycles
    /// terminate and a dependency newly introduced by a lower release is considered in order.
    private Optional<String> next() {
      for (String id : roots) if (!selected.containsKey(id)) return Optional.of(id);
      var pending = new LinkedHashSet<String>();
      for (Wanted wanted : selected.values()) {
        var declared = declarations.get(wanted);
        if (declared == null || unchanged.contains(wanted)) continue;
        pending.addAll(declared.requires());
      }
      pending.removeAll(selected.keySet());
      pending.removeAll(present.components().keySet());
      // A later sibling can introduce constraints. Finish discovering this frontier before
      // deciding whether a missing dependency is a legacy refusal or a reason to backtrack.
      if (!constrained && !unavailable.isEmpty()) {
        pending.removeIf(id -> index.versions(id).isEmpty());
        if (pending.isEmpty()) {
          throw new Ended(
              component(Cause.UNKNOWN_COMPONENT, unavailable.values().iterator().next()));
        }
      }
      if (pending.isEmpty()) return Optional.empty();
      return Optional.of(
          constrained
              ? pending.stream().min(CodePointOrder.INSTANCE).orElseThrow()
              : pending.getFirst());
    }

    /// A lock pin wins over an unpinned request. Explicitly asking for another release requires
    /// --replace, and only a requested id can change its pin.
    private Wanted first(String id) throws EngineIoException {
      var versions =
          index.versions(id).orElseThrow(() -> new Ended(component(Cause.UNKNOWN_COMPONENT, id)));
      var choice = versions.lastEntry();
      if (roots.contains(id) && request.version().isPresent()) {
        var version =
            ComponentVersion.parse(request.version().get())
                .orElseThrow(() -> new Ended(component(Cause.UNKNOWN_VERSION, id)));
        var listed = versions.get(version);
        if (listed == null) throw new Ended(component(Cause.UNKNOWN_VERSION, id));
        choice = Map.entry(version, listed);
      }
      var pin = present.components().get(id);
      if (pin != null && !request.replace() && !pin.equals(choice.getValue().fingerprint())) {
        throw new Ended(pinConflict(id, choice.getKey().toString(), present.components(), roots));
      }
      return new Wanted(id, choice.getKey(), choice.getValue());
    }

    /// A verified archive is fetched once, even if a later choice leads back to it.
    private void choose(Wanted wanted) throws EngineIoException {
      String id = wanted.id();
      Fingerprint fingerprint = wanted.listed().fingerprint();
      if (!bytes.containsKey(wanted)) {
        var stored =
            fingerprint.equals(present.components().get(id))
                ? SiteStore.held(files, fingerprint)
                : Optional.<byte[]>empty();
        byte[] jar = stored.isPresent() ? stored.get() : fetched(host, wanted);
        if (jar.length != wanted.listed().size()) throw new Ended(component(Cause.WRONG_SIZE, id));
        var declaration = declaration(jar, id, files.jar(fingerprint));
        bytes.put(wanted, jar);
        declarations.put(wanted, declaration);
        var initial = new Additions(present.components(), present.libraries());
        var library = carried(id, jar, initial, request, stopped(wanted));
        if (!declaration.constrained()
            && stored.isPresent()
            && library.stream().noneMatch(files -> lacks(id, files, initial))) {
          unchanged.add(wanted);
        } else {
          checkAvailability(wanted, declaration);
        }
      }
      if (!constrained && Objects.requireNonNull(declarations.get(wanted)).constrained()) {
        constrained = true;
        // A legacy traversal may already have visited siblings in declaration order. Reuse
        // the verified bytes, but start the constrained search in code point order.
        selected.clear();
        return;
      }
      selected.put(id, wanted);
    }

    /// A library that may not change ends the search, even where an older release would fit, so the
    /// refusal of one that did not come with the component names the release for the user to choose
    /// another. A release they named is no search.
    private String stopped(Wanted wanted) {
      if (roots.contains(wanted.id()) && request.version().isPresent()) return "";
      return " The search stopped at "
          + wanted.id()
          + " "
          + wanted.version()
          + ". To choose another release, name it with --version.";
    }

    /// Remember the first absent dependency without interrupting discovery of other branches.
    private void checkAvailability(Wanted wanted, JarDeclaration declaration) {
      for (String required : declaration.requires()) {
        if (present.components().containsKey(required) || index.versions(required).isPresent())
          continue;
        // A lone legacy root with a missing direct dependency fails before fetching any
        // dependencies. A retained consumer's minimum also permits reconsideration.
        if (!constrained
            && !declaration.constrained()
            && roots.size() == 1
            && roots.contains(wanted.id())) {
          throw new Ended(component(Cause.UNKNOWN_COMPONENT, required));
        }
        unavailable.put(wanted, required);
        return;
      }
    }

    /// A dependency absent from the index rules out this release alone in a constrained search.
    private Finding missing(Wanted wanted) {
      String required = Objects.requireNonNull(unavailable.get(wanted));
      String minimum =
          Objects.requireNonNull(declarations.get(wanted)).minimumVersions().get(required);
      String need = minimum == null ? required : required + " " + minimum + " or later";
      String reason =
          wanted.id()
              + " "
              + wanted.version()
              + " requires "
              + need
              + ". The index offers no release of "
              + required
              + ". Supply both jars together with "
              + "ae component add --file <"
              + wanted.id()
              + ".jar> --file <"
              + required
              + ".jar> --replace.";
      return new Finding.Named(
          Code.LOCK_COMPONENT,
          Cause.UNKNOWN_REQUIREMENT,
          new Place.WholeFile(files.jar(wanted.listed().fingerprint())),
          wanted.id(),
          FindingCells.NONE,
          reason);
    }

    /// Advance the last movable choice, discarding every later choice including its dependencies.
    private boolean advance() throws EngineIoException {
      while (!selected.isEmpty()) {
        var previous = selected.lastEntry().getValue();
        selected.remove(previous.id());
        String id = previous.id();
        if (roots.contains(id)
            && (request.version().isPresent()
                || (!request.replace() && present.components().containsKey(id)))) continue;
        var lower = index.versions(id).orElseThrow().lowerEntry(previous.version());
        if (lower != null) {
          choose(new Wanted(id, lower.getKey(), lower.getValue()));
          return true;
        }
      }
      return false;
    }

    /// Every candidate is checked by the same registry pass as a disk batch or an offline open.
    private Additions proposal() throws EngineIoException {
      var additions = new Additions(present.components(), present.libraries());
      for (Wanted wanted : selected.values()) {
        var fingerprint = wanted.listed().fingerprint();
        var jar = bytes.get(wanted);
        if (jar == null) throw new IllegalStateException("selected jar was not fetched");
        meet(wanted.id(), fingerprint, jar, additions, request, roots);
        additions.releases().put(wanted.id(), wanted.version());
      }
      return additions;
    }

    /// A failed search cannot promise that the same index will provide a compatible replacement.
    private Finding exhausted(Finding failure) {
      var named = (Finding.Named) failure;
      String choice =
          request
              .version()
              .map(version -> request.id() + " is pinned to " + version + ". ")
              .orElse("");
      return new Finding.Named(
          named.code(),
          named.cause(),
          named.place(),
          named.name(),
          named.cells(),
          choice
              + "No compatible set is available from this index with the remaining pins. "
              + named.reason());
    }
  }

  /// The bytes of one jar of the index, once they are as long as the index says and have the
  /// fingerprint it gives.
  private static byte[] fetched(IndexHost host, Wanted wanted) throws EngineIoException {
    ComponentIndex.Listed listed = wanted.listed();
    // One byte more than the index says, so a jar that is longer shows it and a host that never
    // stops sending is cut off.
    IndexHost.Answer answer =
        host.get("components/" + listed.fingerprint().digits() + ".jar", listed.size() + 1);
    if (!answer.ok()) {
      throw new Ended(component(Cause.UNAVAILABLE, wanted.id()));
    }

    byte[] jar = answer.body();
    if (jar.length != listed.size()) {
      throw new Ended(component(Cause.WRONG_SIZE, wanted.id()));
    }
    if (!Fingerprint.of(jar).equals(listed.fingerprint())) {
      throw new Ended(component(Cause.FINGERPRINT_MISMATCH, wanted.id()));
    }
    return jar;
  }

  /// The distribution file the command line names.
  private DistributionFile distribution(String path) throws EngineIoException {
    byte[] bytes;
    try {
      bytes = Files.readAllBytes(site.resolve(path));
    } catch (IOException e) {
      throw new EngineIoException(path, "reading the file", e);
    }

    return switch (DistributionFile.read(bytes, path)) {
      case Reading.Refused<DistributionFile> refused ->
          throw new Ended(index(refused.refusal().cause(), new Place.WholeFile(path), path));
      case Reading.Accepted<DistributionFile> accepted -> accepted.value();
    };
  }

  /// The index the host serves, once a key of the distribution file has signed the bytes served.
  private static ComponentIndex signedIndex(IndexHost host, DistributionFile distribution)
      throws EngineIoException {
    String address = host.address();
    // One byte more than the limit, so an index that is longer shows it.
    IndexHost.Answer served = host.get("index.json", INDEX_LIMIT + 1);
    if (!served.ok()) {
      throw new Ended(index(Cause.UNAVAILABLE, Place.NONE, address));
    }
    if (served.body().length > INDEX_LIMIT) {
      throw new Ended(index(Cause.TOO_LARGE, Place.NONE, address));
    }

    IndexHost.Answer signature = host.get("index.json.sig", IndexSignature.READ_LIMIT);
    if (!signature.ok()) {
      throw new Ended(index(Cause.UNSIGNED, Place.NONE, address));
    }
    boolean signed =
        IndexSignature.read(signature.body())
            .filter(raw -> IndexSignature.verifies(served.body(), raw, distribution.keys()))
            .isPresent();
    if (!signed) {
      throw new Ended(index(Cause.BAD_SIGNATURE, Place.NONE, address));
    }

    // Only a signed index is read, so one that no listed key signed is refused as such whatever
    // else is wrong with it.
    return switch (ComponentIndex.read(served.body())) {
      case Reading.Refused<ComponentIndex> refused ->
          throw new Ended(index(refused.refusal().cause(), Place.NONE, address));
      case Reading.Accepted<ComponentIndex> accepted -> accepted.value();
    };
  }

  // The form with files

  /// Reads each jar the command line names, in the order given, and meets its component.
  private void fromFiles(ComponentSource.Files files, Additions additions)
      throws EngineIoException {
    var supplied = new ArrayList<Map.Entry<String, byte[]>>();
    var ids = new LinkedHashSet<String>();
    for (String path : files.paths()) {
      byte[] jar;
      try {
        jar = Files.readAllBytes(site.resolve(path));
      } catch (IOException e) {
        throw new EngineIoException(path, "reading the file", e);
      }

      JarDeclaration declared = declaration(jar, path, path);
      ids.add(declared.id());
      supplied.add(Map.entry(declared.id(), jar));
    }
    for (var file : supplied) {
      meet(file.getKey(), Fingerprint.of(file.getValue()), file.getValue(), additions, files, ids);
    }
  }

  /// A duplicate release declaration can prevent recovering the component id from the jar.
  private static JarDeclaration declaration(byte[] jar, String name, String path) {
    return switch (JarDeclaration.inspect(jar)) {
      case Reading.Accepted<JarDeclaration> accepted -> accepted.value();
      case Reading.Refused<JarDeclaration> refused -> {
        var refusal = refused.refusal();
        if (refusal.cause() == Cause.NOT_A_COMPONENT) {
          throw new Ended(component(Cause.NOT_A_COMPONENT, name));
        }
        throw new Ended(
            new Finding.Named(
                Code.LOCK_COMPONENT,
                refusal.cause(),
                new Place.WholeFile(path),
                name,
                FindingCells.NONE,
                refusal.reason()));
      }
    };
  }

  /// Adds the component of a jar from disk, unless the lock to be names it with this jar already
  /// and the site lacks nothing of it, and refuses a component the lock to be names with another
  /// jar.
  private void meet(
      String id,
      Fingerprint fingerprint,
      byte[] jar,
      Additions additions,
      ComponentSource source,
      Set<String> requested)
      throws EngineIoException {
    var locked = additions.locked(id);
    Fingerprint before = locked.orElse(fingerprint);
    boolean changing = !before.equals(fingerprint);
    if (changing && (!source.replace() || additions.met(id))) {
      if (additions.met(id)) throw new Ended(component(Cause.LOCKED, id));
      throw new Ended(
          pinConflict(id, JarDeclaration.release(jar).orElse(""), additions.lock(), requested));
    }

    // An index search has already refused a library that did not come with its component, the one
    // refusal that names a release, and this judges again what changed during a download.
    Optional<CarriedLibrary> library = carried(id, jar, additions, source, "");
    // A jar given twice is met again before the run has stored anything of it.
    if (!changing
        && locked.isPresent()
        && (additions.met(id)
            || (SiteStore.held(files, fingerprint).isPresent()
                && library.stream().noneMatch(files -> lacks(id, files, additions))))) {
      additions.keep(id);
    } else if (changing) {
      additions.replace(id, held(before), fingerprint, jar);
    } else {
      additions.add(id, fingerprint, jar);
    }
    if (library.isPresent()) {
      additions.carry(id, library.get());
    } else if (changing) {
      additions.drop(id);
    }
  }

  /// A jar the lock names, with its release when the site holds the jar.
  private ComponentsAdded.LockedJar held(Fingerprint fingerprint) throws EngineIoException {
    return new ComponentsAdded.LockedJar(
        SiteStore.held(files, fingerprint).flatMap(JarDeclaration::release), fingerprint.text());
  }

  // Carried libraries

  /// The library a component's jar carries, once the run may lock that in place of what the lock it
  /// started from has under the component's id. A locked library that differs changes only with the
  /// component it came with: the run replaces the component's jar, the locked jar, as the site
  /// holds it, carries that library, and nothing of the author's is where it is stored. A component
  /// the run would add whose jar carries none is refused too when the lock has a library under its
  /// id. Only a requested component gets another jar, since an index search never revisits a locked
  /// dependency. With --replace, the reason ends with `after` when the library did not come with
  /// the component. The other reasons say how to clear the way, and the same command then goes on.
  private Optional<CarriedLibrary> carried(
      String id, byte[] jar, Additions additions, ComponentSource source, String after)
      throws EngineIoException {
    Optional<CarriedLibrary> library = CarriedLibrary.of(jar);
    Optional<Fingerprint> locked = additions.libraryAtStart(id);
    if (locked.isEmpty()) {
      return library;
    }

    Optional<Fingerprint> component = additions.lockedAtStart(id);
    boolean sameJar = component.equals(Optional.of(Fingerprint.of(jar)));
    boolean differs =
        library.map(files -> !files.fingerprint().equals(locked.get())).orElse(!sameJar);
    if (!differs) {
      return library;
    }

    if (!source.replace()) {
      throw new Ended(component(Cause.LIBRARY_LOCKED, id));
    }
    String foreign =
        " To use the component's own library, remove "
            + id
            + " under libraries in world.lock and repeat this command. To keep the other library"
            + " too, lock it under another ID and give its elements other names."
            + after;
    if (component.isEmpty()) {
      throw libraryLocked(
          id,
          "The world locks a library under "
              + id
              + " but no component "
              + id
              + ", so the library did not come with this jar."
              + foreign);
    }

    if (!sameJar) {
      byte[] held =
          SiteStore.held(files, component.get())
              .orElseThrow(() ->
                  libraryLocked(
                      id,
                      "The world does not hold the locked jar of "
                          + id
                          + ", so its library cannot be checked. Add the locked release of "
                          + id
                          + " again with --replace, then repeat this command."));
      if (CarriedLibrary.of(held).map(CarriedLibrary::fingerprint).equals(locked)) {
        requireNothingLost(id, locked.get());
        return library;
      }
    }
    throw libraryLocked(
        id,
        "The world locks a library under "
            + id
            + " that did not come with the locked "
            + id
            + "."
            + foreign);
  }

  /// Refuses where the lock would stop naming a directory that holds something of the author's: a
  /// load of the lock to be no longer looks there, so it would drop out of the design without a
  /// word. A place with nothing at it, not even a link, has nothing to lose.
  private void requireNothingLost(String id, Fingerprint locked) throws EngineIoException {
    String directory = files.library(locked);
    for (Finding finding : loaded()) {
      if (!(finding instanceof Finding.Named named
          && named.code() == Code.LOCK_LIBRARY
          && named.name().equals(id))) {
        continue;
      }
      if (EDITED.contains(named.cause())) {
        throw refused(
            named,
            "The files of the library "
                + id
                + " in "
                + directory
                + " were edited, and this update would stop using them. Copy your changes to a"
                + " library of your own under another ID, give its elements other names, then"
                + " delete that directory and repeat this command.");
      }
      // A load calls a plain file or a dangling link at the directory's place a missing library.
      if (named.cause() == Cause.MISSING && SiteStore.at(files, directory).isPresent()) {
        throw refused(
            named,
            "Something that is not a directory is at "
                + directory
                + ", where the library "
                + id
                + " is stored. Move it away, then repeat this command.");
      }
    }
  }

  /// The load's own finding of a library, with the reason an update refuses for it.
  private static Ended refused(Finding.Named load, String reason) {
    return new Ended(
        new Finding.Named(
            load.code(), load.cause(), load.place(), load.name(), FindingCells.NONE, reason));
  }

  /// A refused replacement says which condition of a library's replacement failed.
  private static Ended libraryLocked(String id, String reason) {
    return new Ended(
        new Finding.Named(
            Code.DISTRIBUTION_COMPONENT,
            Cause.LIBRARY_LOCKED,
            Place.NONE,
            id,
            FindingCells.NONE,
            reason));
  }

  /// Whether the site is missing the lock's entry or the directory of the library of a component
  /// the lock names.
  private boolean lacks(String id, CarriedLibrary library, Additions additions) {
    return additions.library(id).isEmpty() || !SiteStore.holdsLibrary(files, library.fingerprint());
  }

  // The end of a run

  /// Checks the lock to be, and writes the jars, the libraries and then the lock, or refuses.
  private Outcome<ComponentsAdded> commit(SiteLock.Present present, Additions additions)
      throws EngineIoException {
    var done = new Outcome.Done<>(new ComponentsAdded(additions.met(), additions.libraryChanges()));
    // A library of a component met as it is may have been edited since it was stored.
    byte[] lock = SiteLock.text(additions.lock(), additions.libraries());
    List<Finding> refusing = refusing(lock, additions);
    if (!refusing.isEmpty()) {
      return new Outcome.Refused<>(refusing);
    }
    if (!additions.changed()) {
      return done;
    }

    store(additions);

    // A person may have edited a library after it was judged, while the run stored its files.
    for (ComponentsAdded.LibraryChange change : done.value().libraries()) {
      requireNothingLost(change.id(), additions.libraryAtStart(change.id()).orElseThrow());
    }
    // Another run or a person may have written the lock while this one waited for the host. The
    // lock to be was made from the lock read at the start, so writing it would drop that change.
    if (!SiteStore.unchanged(files, present)) {
      return new Outcome.Refused<>(List.of(component(Cause.LOCK_CHANGED, additions.first())));
    }
    SiteStore.writeLock(files, lock, durability);
    return done;
  }

  /// Stores the jars and then the libraries, and makes them durable before the lock can name them.
  private void store(Additions additions) throws EngineIoException {
    for (Map.Entry<Fingerprint, byte[]> jar : additions.jars().entrySet()) {
      SiteStore.storeJar(files, jar.getKey(), jar.getValue(), durability);
    }
    SiteStore.syncJars(files, durability);

    for (CarriedLibrary library : additions.carried().values()) {
      SiteStore.storeLibrary(files, library, durability);
    }
    if (!additions.carried().isEmpty()) {
      SiteStore.syncLibraries(files, durability);
    }
  }

  /// The findings that refuse the run: of those a load of the candidate gives before it loads a
  /// class, in the order a load gives them, each that a load of the site as it is does not give and
  /// each that [#refusesAnyway] keeps although the site gives it.
  private List<Finding> refusing(byte[] lock, Additions additions) throws EngineIoException {
    var candidate = new ComponentRegistry.Candidate(lock, additions.jars(), additions.releases());
    Set<String> carried = additions.carried().keySet();
    var jars = new LinkedHashSet<Place>();
    for (String id : carried) {
      // The lock to be names every component whose library the run carries.
      additions.locked(id).ifPresent(jar -> jars.add(new Place.WholeFile(files.jar(jar))));
    }

    List<Finding> known = loaded().stream().map(ComponentAdder::withoutUnmetNames).toList();
    var proposed =
        layout == null
            ? ComponentRegistry.read(site, candidate)
            : ComponentRegistry.read(layout, candidate);
    return findings(proposed).stream()
        .filter(finding ->
            !known.contains(withoutUnmetNames(finding))
                || refusesAnyway(finding, carried, jars)
                || (finding instanceof Finding.Named named
                    && named.batchAdvice()
                    && (additions.met(named.name()) || additions.met(named.provider()))))
        .toList();
  }

  /// The findings a load of the site as it is gives.
  private List<Finding> loaded() throws EngineIoException {
    return findings(layout == null ? ComponentRegistry.read(site) : ComponentRegistry.read(layout));
  }

  /// The finding, without the names of the components it lacks if it is of an unmet requirement.
  /// Adding one of several missing components shortens that list, and the finding stays one that
  /// the site already gives.
  private static Finding withoutUnmetNames(Finding finding) {
    return finding instanceof Finding.Named named && named.cause() == Cause.UNKNOWN_REQUIREMENT
        ? new Finding.Named(named.code(), named.cause(), named.place(), named.name())
        : finding;
  }

  /// Whether a finding is of a component whose library the run carries, by its name or by its place
  /// at the component's jar, and of what that jar or library holds. The run would answer that the
  /// component is there while it cannot be used, or would store and lock what a jar the registry
  /// refuses holds.
  static boolean refusesAnyway(Finding finding, Set<String> carried, Set<Place> jars) {
    boolean ofCarried =
        jars.contains(finding.place())
            || (finding instanceof Finding.Named named && carried.contains(named.name()));
    return ofCarried
        && !OF_THE_SITE.getOrDefault(finding.code(), Set.of()).contains(finding.cause());
  }

  private static List<Finding> findings(Outcome<Families> read) {
    return read instanceof Outcome.Refused<Families> refused ? refused.findings() : List.of();
  }

  private static Finding index(Cause cause, Place place, String name) {
    return new Finding.Named(Code.DISTRIBUTION_INDEX, cause, place, name);
  }

  private static Finding component(Cause cause, String name) {
    return new Finding.Named(Code.DISTRIBUTION_COMPONENT, cause, Place.NONE, name);
  }

  /// A refused pin names its release and the consumers that may need to change with it.
  private Finding pinConflict(
      String id, String wanted, Map<String, Fingerprint> pins, Set<String> requested)
      throws EngineIoException {
    var locked =
        SiteStore.held(files, Objects.requireNonNull(pins.get(id)))
            .flatMap(JarDeclaration::release);
    if (locked.isEmpty() || wanted.isEmpty()) return component(Cause.LOCKED, id);
    var ids = new LinkedHashSet<>(requested);
    for (var entry : pins.entrySet()) {
      var declared = SiteStore.held(files, entry.getValue()).flatMap(JarDeclaration::read);
      if (declared.isPresent() && declared.get().requires().contains(id)) ids.add(entry.getKey());
    }
    return new Finding.Named(
        Code.DISTRIBUTION_COMPONENT,
        Cause.LOCKED,
        Place.NONE,
        id,
        FindingCells.NONE,
        "The world locks "
            + id
            + " "
            + locked.get()
            + ", and only --replace changes that to "
            // A jar can be built again without a new release, and then only its bytes differ.
            + (wanted.equals(locked.get()) ? "another jar of " + wanted : wanted)
            + ". "
            + ComponentRegistry.replacementCommands(ids));
  }
}
