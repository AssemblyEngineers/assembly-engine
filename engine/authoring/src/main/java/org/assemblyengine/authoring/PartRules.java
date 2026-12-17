package org.assemblyengine.authoring;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.solve.LockedComponent;
import org.assemblyengine.engine.solve.PartClasses;

/// The rules the worker judges each authoring part of a load by, before any class of any part
/// loads. A part gets the cause of the first rule it breaks, in this order: it reads as a jar, its
/// API level is accepted, it holds a class of each package it exports, it holds its entry class, it
/// holds no class of either API's packages, it shares no package with an engine part of the load or
/// with another part, and its entry class is one the worker can construct and call.
final class PartRules {
  private static final String AUTHORING = "org.assemblyengine.authoring.api.Authoring";
  private static final String NO_ARGUMENTS = "()V";

  private PartRules() {}

  /// The cause of the first rule each part breaks, by component id, holding only the parts that
  /// break one.
  ///
  /// @param components every component of the load, in code point order of id
  static SortedMap<String, Cause> broken(List<LockedComponent> components) {
    var parts = new TreeMap<String, LockedComponent.AuthoringPart>(CodePointOrder.INSTANCE);
    components.forEach(
        component -> component.authoring().ifPresent(part -> parts.put(component.id(), part)));

    var broken = new TreeMap<String, Cause>(CodePointOrder.INSTANCE);
    parts.forEach((id, part) -> alone(part).ifPresent(cause -> broken.put(id, cause)));

    // Another part counts for a shared package only when it broke none of the rules before this
    // one, so the parts judged so far are those the comparison reads. Every engine part counts.
    var counted = new TreeMap<String, SortedSet<String>>(CodePointOrder.INSTANCE);
    parts.forEach((id, part) -> {
      if (!broken.containsKey(id)) {
        counted.put(id, packages(classes(part)));
      }
    });
    var enginePackages = new TreeSet<String>(CodePointOrder.INSTANCE);
    components.forEach(component -> enginePackages.addAll(component.packages()));
    counted.forEach((id, packages) -> {
      boolean shared =
          packages.stream().anyMatch(enginePackages::contains)
              || counted.entrySet().stream()
                  .anyMatch(other ->
                      !other.getKey().equals(id)
                          && other.getValue().stream().anyMatch(pkg -> packages.contains(pkg)));
      if (shared) {
        broken.put(id, Cause.SHADOWS_COMPONENT);
      }
    });

    parts.forEach((id, part) -> {
      if (!broken.containsKey(id) && !constructible(part)) {
        broken.put(id, Cause.INVALID_ENTRY);
      }
    });
    return broken;
  }

  /// The cause of the first rule before the shared packages that a part breaks on its own.
  private static Optional<Cause> alone(LockedComponent.AuthoringPart part) {
    if (part.classes() instanceof PartClasses.Refused(Cause cause)) {
      return Optional.of(cause);
    }
    if (!AuthoringLevel.accepts(part.api())) {
      return Optional.of(Cause.UNSUPPORTED_API);
    }

    SortedSet<String> names = classes(part).names();
    SortedSet<String> packages = packages(classes(part));
    if (!packages.containsAll(part.exports())) {
      return Optional.of(Cause.UNKNOWN_EXPORT);
    }
    if (!names.contains(part.entry())) {
      return Optional.of(Cause.UNKNOWN_ENTRY);
    }
    if (packages.stream().anyMatch(ApiPackages::contains)) {
      return Optional.of(Cause.SHADOWS_API);
    }
    return Optional.empty();
  }

  /// Whether the entry class is public, neither abstract nor an interface, an `Authoring` directly
  /// or through a class or an interface the part holds, and has a public constructor that takes no
  /// argument. It is judged from the class files alone, so nothing loads.
  private static boolean constructible(LockedComponent.AuthoringPart part) {
    PartClasses.Read classes = classes(part);
    Optional<ClassHeader> entry = ClassHeader.read(classes.bytes(part.entry()));
    if (entry.isEmpty()) {
      return false;
    }
    ClassHeader header = entry.get();
    boolean concrete =
        (header.access() & ClassHeader.PUBLIC) != 0
            && (header.access() & (ClassHeader.INTERFACE | ClassHeader.ABSTRACT)) == 0;
    boolean constructor =
        header.methods().stream()
            .anyMatch(method ->
                method.name().equals("<init>")
                    && method.descriptor().equals(NO_ARGUMENTS)
                    && (method.access() & ClassHeader.PUBLIC) != 0);
    return concrete && constructor && authoring(header, classes);
  }

  /// Whether a class names `Authoring` among its interfaces, or reaches a type that does through
  /// the superclasses and interfaces the part holds.
  private static boolean authoring(ClassHeader start, PartClasses.Read classes) {
    var seen = new TreeSet<String>(CodePointOrder.INSTANCE);
    var pending = new ArrayDeque<ClassHeader>(List.of(start));
    while (!pending.isEmpty()) {
      ClassHeader header = pending.remove();
      if (header.interfaces().contains(AUTHORING)) {
        return true;
      }

      var supertypes = new ArrayList<>(header.interfaces());
      header.superclass().ifPresent(supertypes::add);
      for (String supertype : supertypes) {
        if (classes.names().contains(supertype) && seen.add(supertype)) {
          ClassHeader.read(classes.bytes(supertype)).ifPresent(pending::add);
        }
      }
    }
    return false;
  }

  /// The classes of a part that reads as a jar, which every rule after the first may assume.
  static PartClasses.Read classes(LockedComponent.AuthoringPart part) {
    return switch (part.classes()) {
      case PartClasses.Read read -> read;
      case PartClasses.Refused refused ->
          throw new IllegalStateException(
              "a part refused as a jar for " + refused.cause().text() + " was read on");
    };
  }

  /// The package of each class a part holds.
  static SortedSet<String> packages(PartClasses.Read classes) {
    var packages = new TreeSet<String>(CodePointOrder.INSTANCE);
    classes.names().forEach(name -> packages.add(ApiPackages.packageOf(name)));
    return packages;
  }
}
