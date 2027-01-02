package org.assemblyengine.engine.solve;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.editor.SocketFacts;

/// One component of a load, as its jar gives the worker what it reads of the component: the
/// packages of its engine part, its closure, its authoring part, and a class loader for its engine
/// part that no `register` has run in.
///
/// @param id the component's id
/// @param path the path the jar was read from, relative to the site directory: the `components`
///   directory of the lock's store, the digest of its fingerprint and `.jar`
/// @param packages the package of each class its engine part holds, in code point order, where the
///   unnamed package is empty
/// @param closure the ids of the components its `requires` lead to, directly or not, never itself,
///   in code point order
/// @param authoring its authoring part, when its `component.json` declares one
/// @param engine the class loader of its engine part, which finds a class of its own jar and an
///   export of a component of its closure, as a load's class loader does
/// @param source the component's checked direct requirements and locked identity
/// @param sockets the Engine openings of this owner, absent when only archives were read
public record LockedComponent(
    String id,
    String path,
    List<String> packages,
    List<String> closure,
    Optional<AuthoringPart> authoring,
    ClassLoader engine,
    Optional<Source> source,
    SocketFacts.Batch sockets) {
  /// The checked descriptor and archive identity, without any executable registration.
  public record Source(List<String> requires, Fingerprint fingerprint, Optional<String> version) {
    /// Preserve only direct requirements.
    public Source {
      requires = List.copyOf(requires);
    }
  }

  /// A component without retained socket facts.
  public LockedComponent(
      String id,
      String path,
      List<String> packages,
      List<String> closure,
      Optional<AuthoringPart> authoring,
      ClassLoader engine) {
    this(
        id,
        path,
        packages,
        closure,
        authoring,
        engine,
        Optional.empty(),
        SocketFacts.Batch.UNAVAILABLE);
  }

  /// Copies the lists and checks the parts.
  public LockedComponent {
    Objects.requireNonNull(id, "a component needs its id");
    Objects.requireNonNull(path, "a component needs its jar's path");
    packages = List.copyOf(packages);
    closure = List.copyOf(closure);
    Objects.requireNonNull(authoring, "a component needs its authoring part, empty for none");
    Objects.requireNonNull(engine, "a component needs the class loader of its engine part");
    Objects.requireNonNull(source, "source");
    Objects.requireNonNull(sockets, "sockets");
  }

  /// The `authoring` member of a component's `component.json` and its part's data read as a jar.
  ///
  /// @param api the authoring API level the part was built against, as written
  /// @param entry the binary name of the part's entry class
  /// @param exports the packages the part offers to the authoring parts of other components, in the
  ///   order written
  /// @param classes the classes the part holds, or the cause of the jar rule it breaks
  public record AuthoringPart(String api, String entry, List<String> exports, PartClasses classes) {
    /// Copies the exports and checks the parts.
    public AuthoringPart {
      Objects.requireNonNull(api, "an authoring part needs its API level");
      Objects.requireNonNull(entry, "an authoring part needs its entry");
      exports = List.copyOf(exports);
      Objects.requireNonNull(classes, "an authoring part needs its classes");
    }
  }
}
