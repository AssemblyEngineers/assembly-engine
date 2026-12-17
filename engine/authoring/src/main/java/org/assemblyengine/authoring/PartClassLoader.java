package org.assemblyengine.authoring;

import java.util.Optional;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.solve.PartClasses;

/// The class loader of one authoring part. A name resolves by the first of these routes that finds
/// it: the platform, whole, whatever the allow-list of an engine part says; either API, from the
/// worker's own class loader; a package the authoring part of a component of the closure exports,
/// from that part alone; the class loader of the component's own engine part; and last the part
/// itself. Any other class is not found. So two parts' code cannot shadow each other, and a name
/// means the same class on every machine. It is no sandbox: the part is ordinary Java.
///
/// It defines each class of its part itself, from bytes read when the part was checked, and finds
/// no resource, since [ClassLoader] finds none and this class adds no way to.
final class PartClassLoader extends ClassLoader {
  static {
    // Parts may export to each other both ways, so each may load from the other while the other
    // loads from it: a lock per class name keeps that from deadlocking.
    registerAsParallelCapable();
  }

  // One set of API classes for every part, the worker's own.
  private static final ClassLoader API = Authoring.class.getClassLoader();

  private final PartClasses.Read classes;
  private final SortedSet<String> names;
  private final ClassLoader engine;
  private final SortedMap<String, PartClassLoader> exporters =
      new TreeMap<>(CodePointOrder.INSTANCE);

  /// A class loader for the classes of one part.
  ///
  /// @param id the component id, which names the loader with `/authoring`
  /// @param engine the class loader of the component's own engine part
  PartClassLoader(String id, PartClasses.Read classes, ClassLoader engine) {
    super(id + "/authoring", ClassLoader.getPlatformClassLoader());
    this.classes = classes;
    this.names = classes.names();
    this.engine = engine;
  }

  /// Takes the classes of a package that the part of a component of the closure exports from that
  /// part alone. The worker calls this for every export before any class of any part loads.
  void exportedBy(String pkg, PartClassLoader exporter) {
    exporters.put(pkg, exporter);
  }

  /// Follows the routes in their order, never asking a parent first.
  @Override
  protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
    synchronized (getClassLoadingLock(name)) {
      Class<?> loaded = findLoadedClass(name);
      if (loaded == null) {
        loaded = route(name);
      }
      if (resolve) {
        resolveClass(loaded);
      }
      return loaded;
    }
  }

  /// The class a name resolves to by the routes after the classes this loader already defined.
  private Class<?> route(String name) throws ClassNotFoundException {
    Optional<Class<?>> platform = platform(name);
    if (platform.isPresent()) {
      return platform.get();
    }

    String pkg = ApiPackages.packageOf(name);
    if (ApiPackages.contains(pkg)) {
      return API.loadClass(name);
    }
    PartClassLoader exporter = exporters.get(pkg);
    if (exporter != null) {
      return exporter.own(name);
    }
    try {
      return engine.loadClass(name);
    } catch (ClassNotFoundException notInEngine) {
      // The engine part's loader finds a class of its own jar and an export of its closure; a name
      // it does not find is looked for in the part last.
      return own(name, notInEngine);
    }
  }

  /// A class the platform class loader finds, whether it or the bootstrap class loader defines it.
  private static Optional<Class<?>> platform(String name) {
    try {
      return Optional.of(Class.forName(name, false, ClassLoader.getPlatformClassLoader()));
    } catch (ClassNotFoundException _) {
      // A class the platform does not hold is looked for by the routes after it.
      return Optional.empty();
    }
  }

  /// A class of this part, defined here the first time it is asked for.
  Class<?> own(String name) throws ClassNotFoundException {
    synchronized (getClassLoadingLock(name)) {
      Class<?> loaded = findLoadedClass(name);
      if (loaded != null) {
        return loaded;
      }
      if (!names.contains(name)) {
        throw new ClassNotFoundException(name);
      }
      byte[] bytes = classes.bytes(name);
      return defineClass(name, bytes, 0, bytes.length);
    }
  }

  /// A class of this part, or the failure of the route before when the part does not hold it.
  private Class<?> own(String name, ClassNotFoundException before) throws ClassNotFoundException {
    if (!names.contains(name)) {
      throw before;
    }
    return own(name);
  }
}
