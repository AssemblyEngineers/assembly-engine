package org.assemblyengine.engine.registry.isolation;

import java.util.SortedMap;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.extension.api.Component;

/// The class loader of one component, the isolation boundary of the component load: a class of the
/// engine outside the API, of a component outside this one's closure of `requires`, or in a package
/// a component of the closure does not export is not found.
///
/// It asks the platform class loader first. After that it takes a class in an API package from the
/// class loader that defines the engine's own API, a class in a package a component of the closure
/// exports from that component's own jar, and any other class from its own jar alone. It defines
/// every class of its jar itself, from bytes read when the jar was checked, and it finds no
/// resource of any jar, since [ClassLoader] finds none and this class adds no way to.
public final class ComponentClassLoader extends ClassLoader {
  static {
    // Two components may require each other, so each may load from the other's jar while the
    // other loads from its own: a lock per class name keeps that from deadlocking.
    registerAsParallelCapable();
  }

  // The API is one set of classes for every load. It holds no mutable static field, so sharing it
  // carries nothing from one load to the next.
  private static final ClassLoader API = Component.class.getClassLoader();

  private final SortedMap<String, byte[]> classes;
  private final SortedMap<String, ComponentClassLoader> exporters =
      new TreeMap<>(CodePointOrder.INSTANCE);

  /// A class loader for the classes of one component's jar.
  ///
  /// @param id the component id, which names the loader
  /// @param classes the bytes of each class the jar holds, by binary name
  public ComponentClassLoader(String id, SortedMap<String, byte[]> classes) {
    super(id, ClassLoader.getPlatformClassLoader());
    this.classes = classes;
  }

  /// Takes the classes of a package a component of the closure exports from that component's jar,
  /// whatever components stand between the two. The load calls this for every export before it
  /// loads any class.
  public void exportedBy(String pkg, ComponentClassLoader exporter) {
    exporters.put(pkg, exporter);
  }

  /// Accepts only platform-defined results before following the component's routes.
  @Override
  protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
    synchronized (getClassLoadingLock(name)) {
      Class<?> loaded = findLoadedClass(name);
      if (loaded == null) {
        loaded = Reach.platformClass(name).orElse(null);
        if (loaded == null) {
          loaded = findClass(name);
        }
      }
      if (resolve) {
        resolveClass(loaded);
      }
      return loaded;
    }
  }

  /// Finds a class the platform class loader does not.
  @Override
  protected Class<?> findClass(String name) throws ClassNotFoundException {
    String pkg = Api.packageOf(name);
    if (Api.PACKAGES.contains(pkg)) {
      return API.loadClass(name);
    }

    ComponentClassLoader exporter = exporters.get(pkg);
    if (exporter != null) {
      return exporter.own(name);
    }
    return own(name);
  }

  /// A class of this loader's own jar, defined by this loader the first time it is asked for.
  ///
  /// @throws ClassNotFoundException when the jar holds no class of that name
  Class<?> own(String name) throws ClassNotFoundException {
    synchronized (getClassLoadingLock(name)) {
      Class<?> loaded = findLoadedClass(name);
      if (loaded != null) {
        return loaded;
      }

      byte[] bytes = classes.get(name);
      if (bytes == null) {
        throw new ClassNotFoundException(name);
      }

      return defineClass(name, bytes, 0, bytes.length);
    }
  }
}
