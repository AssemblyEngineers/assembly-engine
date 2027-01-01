package org.assemblyengine.engine.distribution;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.command.ComponentsAdded;
import org.assemblyengine.engine.command.ComponentsRemoved;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.FindingCells;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.index.IndexFiles;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.layout.WorldFormat;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.registry.CarriedLibrary;
import org.assemblyengine.engine.registry.ComponentRegistry;
import org.assemblyengine.engine.registry.JarDeclaration;
import org.assemblyengine.engine.registry.LibraryUses;
import org.assemblyengine.engine.registry.SiteLock;
import org.assemblyengine.engine.store.FileDurability;
import org.assemblyengine.engine.store.RegistryFiles;

/// Removes components from a world's lock, each with the library that came with it. A run judges
/// all the components together against the lock that would remain and reports everything that
/// stands in the way, so that a person clears it in one go. The lock is the only file it writes,
/// and nothing is deleted: a plan made before still finds the jars it names, and what a person may
/// want to delete is in the result. A jar that is missing or broken does not keep its component in
/// the lock, because nothing here loads a class of a component.
public final class ComponentRemover {
  private static final String WORLD = "world.ae";

  private final WorldView layout;
  private final RegistryFiles files;
  private final LockedSite current;

  /// A remover on the lock of a world.
  public ComponentRemover(WorldView layout) {
    this.layout = layout;
    files = RegistryFiles.of(layout);
    current = new LockedSite(layout.root(), layout, files);
  }

  /// Removes the components, or refuses with every finding that says why and changes nothing.
  ///
  /// @throws EngineIoException when a file cannot be read or the lock cannot be written
  public Outcome<ComponentsRemoved> remove(Collection<String> ids) throws EngineIoException {
    if (layout.features().contains(WorldFormat.SHARED_CLAIMS)) {
      // An apply must not introduce a new claim between the history check and the lock replacement.
      try (var _ = IndexFiles.sharedLock((OpenedWorld) layout, FileDurability.SYSTEM)) {
        return removeLocked(ids);
      }
    }
    return removeLocked(ids);
  }

  /// Serialize component edits within the shared world's ownership lock when one is required.
  private Outcome<ComponentsRemoved> removeLocked(Collection<String> ids) throws EngineIoException {
    try (var _ = ComponentsLock.take(files)) {
      return switch (current.lock()) {
        case Outcome.Refused<SiteLock.Present> refused -> refused.refusedAs();
        case Outcome.Done<SiteLock.Present> present -> remove(ids, present.value());
      };
    }
  }

  /// Removes the components from the lock that was read, unless the world has another lock by then.
  Outcome<ComponentsRemoved> remove(Collection<String> ids, SiteLock.Present present)
      throws EngineIoException {
    var removal = Removal.of(ids, present);
    Outcome<BuiltElements> built = BuiltElements.read(layout);

    List<Finding> refusals = refusals(removal, built);
    if (!refusals.isEmpty() || !(built instanceof Outcome.Done<BuiltElements>(var index))) {
      return new Outcome.Refused<>(refusals);
    }

    byte[] lock = SiteLock.text(removal.components(), removal.libraries());
    List<Finding> worse = worse(lock);
    if (!worse.isEmpty()) return new Outcome.Refused<>(worse);

    ComponentsRemoved done = result(removal, index.all());
    for (Map.Entry<String, Fingerprint> library : removal.withdrawn().entrySet()) {
      // A person may have edited the library since it was judged.
      Optional<Finding> lost = current.lost(library.getKey(), library.getValue(), "removal");
      if (lost.isPresent()) return new Outcome.Refused<>(List.of(lost.get()));
    }
    if (!SiteStore.unchanged(files, present)) {
      return new Outcome.Refused<>(
          List.of(
              new Finding.Named(
                  Code.COMPONENT_REMOVAL, Cause.LOCK_CHANGED, Place.NONE, removal.ids().first())));
    }
    SiteStore.writeLock(files, lock, FileDurability.SYSTEM);
    return new Outcome.Done<>(done);
  }

  /// What one call takes out of the lock it read, and what stays. An ID the lock names no component
  /// for takes nothing out, not even a library locked under it.
  ///
  /// @param ids the IDs of the call
  /// @param present the lock that was read
  /// @param components the components that stay
  /// @param libraries the libraries that stay
  /// @param withdrawn the libraries that leave
  private record Removal(
      SortedSet<String> ids,
      SiteLock.Present present,
      SortedMap<String, Fingerprint> components,
      SortedMap<String, Fingerprint> libraries,
      SortedMap<String, Fingerprint> withdrawn) {
    /// Sorts what the lock names into what leaves with the IDs and what stays.
    static Removal of(Collection<String> named, SiteLock.Present present) {
      var ids = new TreeSet<>(CodePointOrder.INSTANCE);
      ids.addAll(named);

      var components = new TreeMap<String, Fingerprint>(CodePointOrder.INSTANCE);
      components.putAll(present.components());
      var libraries = new TreeMap<String, Fingerprint>(CodePointOrder.INSTANCE);
      libraries.putAll(present.libraries());
      var withdrawn = new TreeMap<String, Fingerprint>(CodePointOrder.INSTANCE);
      for (String id : ids) {
        if (components.remove(id) == null) continue;
        Fingerprint library = libraries.remove(id);
        if (library != null) withdrawn.put(id, library);
      }
      return new Removal(ids, present, components, libraries, withdrawn);
    }
  }

  // What stands in the way

  /// Every refusal of every ID, in code point order of the IDs, and then the finding that kept the
  /// index from being read, which is of no ID.
  private List<Finding> refusals(Removal removal, Outcome<BuiltElements> built)
      throws EngineIoException {
    Map<String, List<String>> uses = libraryUses(removal);
    Map<String, List<String>> requires = requirements(removal);

    var refusals = new ArrayList<Finding>();
    for (String id : removal.ids()) {
      if (!removal.present().components().containsKey(id)) {
        refusals.add(
            new Finding.Named(Code.COMPONENT_REMOVAL, Cause.UNKNOWN_COMPONENT, Place.NONE, id));
        continue;
      }
      used(id, removal, uses, refusals);
      required(id, requires, refusals);
      if (built instanceof Outcome.Done<BuiltElements>(BuiltElements index)) {
        built(id, removal, index, refusals);
      }
      Fingerprint library = removal.withdrawn().get(id);
      if (library != null) {
        library(id, library, removal.present()).ifPresent(refusals::add);
      }
    }
    if (built instanceof Outcome.Refused<BuiltElements>(var findings)) refusals.addAll(findings);
    return refusals;
  }

  /// The IDs each library that stays uses. A library that is edited or broken gives none, and a
  /// load of the world already reports it.
  private Map<String, List<String>> libraryUses(Removal removal) throws EngineIoException {
    var uses = new TreeMap<String, List<String>>(CodePointOrder.INSTANCE);
    for (Map.Entry<String, Fingerprint> library : removal.libraries().entrySet()) {
      LibraryUses.of(layout, library.getValue()).ifPresent(ids -> uses.put(library.getKey(), ids));
    }
    return uses;
  }

  /// The IDs each component that stays requires. A jar that is missing or broken gives none, and a
  /// load of the world already reports it.
  private Map<String, List<String>> requirements(Removal removal) throws EngineIoException {
    var requires = new TreeMap<String, List<String>>(CodePointOrder.INSTANCE);
    for (Map.Entry<String, Fingerprint> component : removal.components().entrySet()) {
      SiteStore.held(files, component.getValue())
          .flatMap(JarDeclaration::read)
          .ifPresent(declared -> requires.put(component.getKey(), declared.requires()));
    }
    return requires;
  }

  /// Refuses a component that the world or a library that stays names under `uses`.
  ///
  /// @param uses the ids each of those libraries uses
  private void used(
      String id, Removal removal, Map<String, List<String>> uses, List<Finding> refusals) {
    if (layout.uses().contains(id)) {
      refusals.add(
          refusal(
              Cause.USED,
              new Place.WholeFile(WORLD),
              id,
              "The world uses "
                  + id
                  + ". Take its elements out of the designs, plan and apply that change, then"
                  + " remove "
                  + id
                  + " from uses in world.ae and repeat this command."));
    }
    for (Map.Entry<String, Fingerprint> locked : removal.libraries().entrySet()) {
      String library = locked.getKey();
      if (!uses.getOrDefault(library, List.of()).contains(id)) continue;
      // Only a library that came with a component leaves the lock with one.
      String remove =
          removal.components().containsKey(library)
              ? " in the same command"
              : " under libraries in world.lock first";
      refusals.add(
          refusal(
              Cause.USED,
              new Place.WholeFile(LibraryUses.file(layout, locked.getValue())),
              id,
              "The locked library "
                  + library
                  + " uses "
                  + id
                  + ". Remove "
                  + library
                  + remove
                  + ", or keep "
                  + id
                  + "."));
    }
  }

  /// Refuses a component once for each component that stays and requires it.
  private static void required(
      String id, Map<String, List<String>> requires, List<Finding> refusals) {
    requires.forEach((component, required) -> {
      if (required.contains(id)) {
        refusals.add(
            refusal(
                Cause.REQUIRED,
                Place.NONE,
                id,
                "The locked component "
                    + component
                    + " requires "
                    + id
                    + ". Remove both in one command, or keep "
                    + id
                    + "."));
      }
    });
  }

  /// Refuses while the index records blocks of the component, with the steps that give up those
  /// records. An element of a library leaves the design only with the library, so the steps name
  /// it. A plan writes nothing for an element that left, so the text says that the blocks stay.
  private void built(String id, Removal removal, BuiltElements index, List<Finding> refusals) {
    SortedSet<String> elements = index.of(id);
    if (elements.isEmpty()) return;

    var reason =
        new StringBuilder(
                layout.features().contains(WorldFormat.SHARED_CLAIMS)
                    ? "The world still has applied claims of "
                    : "The world still has blocks of ")
            .append(id)
            .append(", built by the ")
            .append(elements(elements))
            .append(".");
    if (!layout.uses().contains(id)) {
      reason.append(" Add ").append(id).append(" to uses in world.ae again.");
    }
    var designed = new TreeSet<>(elements);
    for (Map.Entry<String, Fingerprint> library : removal.withdrawn().entrySet()) {
      SortedSet<String> declared = declaredBy(library.getValue(), elements);
      if (declared.isEmpty()) continue;
      designed.removeAll(declared);
      reason
          .append(" Remove ")
          .append(library.getKey())
          .append(" under libraries in world.lock, because that library declares the ")
          .append(elements(declared))
          .append(".");
    }
    if (!designed.isEmpty()) {
      boolean one = designed.size() == 1;
      reason
          .append(" If ")
          .append(
              !designed.equals(elements)
                  ? "the " + elements(designed)
                  : one ? "this element" : "these elements")
          .append(
              one
                  ? " is still in a design, take it out."
                  : " are still in a design, take them out.");
    }
    reason
        .append(" Plan and apply, then remove ")
        .append(id)
        .append(" from uses and repeat this command. These steps leave the blocks in the world. To")
        .append(" take them out too, first roll back the apply that built them.");
    refusals.add(refusal(Cause.BUILT, Place.NONE, id, reason.toString()));
  }

  /// The elements of a selection that a library declares, or none when it cannot be read.
  private SortedSet<String> declaredBy(Fingerprint library, SortedSet<String> elements) {
    var declared = new TreeSet<>(elements);
    declared.retainAll(DeclaredElements.in(layout, files.library(library)).orElse(Set.of()));
    return declared;
  }

  /// Shared worlds need full names even when the selected assembly owns every listed claim.
  private String elements(SortedSet<String> full) {
    List<String> names = local(full);
    int last = names.size() - 1;
    return last == 0
        ? "element " + names.getFirst()
        : "elements " + String.join(", ", names.subList(0, last)) + " and " + names.get(last);
  }

  private List<String> local(SortedSet<String> full) {
    if (layout.features().contains(WorldFormat.SHARED_CLAIMS)) return List.copyOf(full);
    return full.stream().map(layout.scope()::local).toList();
  }

  /// Refuses a library under the component's ID unless the locked jar carries that very library and
  /// its directory holds nothing of the author's.
  private Optional<Finding> library(String id, Fingerprint library, SiteLock.Present present)
      throws EngineIoException {
    Optional<byte[]> jar =
        SiteStore.held(files, Objects.requireNonNull(present.components().get(id)));
    if (jar.isEmpty()) {
      return Optional.of(
          refusal(
              Cause.LIBRARY_LOCKED,
              Place.NONE,
              id,
              "The world does not hold the locked jar of "
                  + id
                  + ", so its library cannot be checked. Add the locked release of "
                  + id
                  + " again with --replace, or remove "
                  + id
                  + " under libraries in world.lock. Then repeat this command."));
    }
    if (!CarriedLibrary.of(jar.get())
        .map(CarriedLibrary::fingerprint)
        .equals(Optional.of(library))) {
      return Optional.of(
          refusal(
              Cause.LIBRARY_LOCKED,
              Place.NONE,
              id,
              "The world locks a library under "
                  + id
                  + " that did not come with the locked "
                  + id
                  + ". To keep that library, lock it under another ID. Then remove "
                  + id
                  + " under libraries in world.lock and repeat this command."));
    }
    return current.lost(id, library, "removal");
  }

  private static Finding refusal(Cause cause, Place place, String id, String reason) {
    return new Finding.Named(Code.COMPONENT_REMOVAL, cause, place, id, FindingCells.NONE, reason);
  }

  /// The findings a load gives with the new lock and does not give now.
  private List<Finding> worse(byte[] lock) throws EngineIoException {
    List<Finding> known = current.loaded().stream().map(ComponentRemover::withoutAdvice).toList();
    return current.loaded(new ComponentRegistry.Candidate(lock, Map.of())).stream()
        .filter(finding -> !known.contains(withoutAdvice(finding)))
        .toList();
  }

  /// The finding without the parts that change when another component leaves the lock. A release
  /// finding suggests a command that lists every component with a failing release, so its text gets
  /// shorter although the two releases it is about are the same.
  private static Finding withoutAdvice(Finding finding) {
    return finding instanceof Finding.Named named && named.releaseRefusal()
        ? new Finding.Named(
            named.code(),
            named.cause(),
            named.place(),
            named.name(),
            FindingCells.NONE,
            "",
            Finding.Propagation.NONE,
            named.provider())
        : LockedSite.withoutUnmetNames(finding);
  }

  // What the run did

  /// What the run is about to do, read while the jars and the libraries are still in the lock.
  ///
  /// @param built every element with blocks in the world
  private ComponentsRemoved result(Removal removal, SortedSet<String> built)
      throws EngineIoException {
    var removed = new ArrayList<ComponentsRemoved.Removed>();
    for (String id : removal.ids()) {
      Fingerprint jar = Objects.requireNonNull(removal.present().components().get(id));
      removed.add(new ComponentsRemoved.Removed(id, current.jar(jar)));
    }

    var libraries = new ArrayList<ComponentsAdded.LibraryChange>();
    var withdrawn = new TreeSet<>(CodePointOrder.INSTANCE);
    for (Map.Entry<String, Fingerprint> library : removal.withdrawn().entrySet()) {
      libraries.add(
          new ComponentsAdded.LibraryChange(
              library.getKey(), library.getValue().text(), Optional.empty()));
      withdrawn.addAll(declaredBy(library.getValue(), built));
    }
    return new ComponentsRemoved(
        removed, libraries, local(withdrawn), LeftInPlace.of(layout, removal.ids()));
  }
}
