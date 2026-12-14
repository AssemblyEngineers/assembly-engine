package org.assemblyengine.build;

import org.gradle.api.provider.Property;

/// The per-module settings of the `assembly.java` convention.
public abstract class AssemblyExtension {
  /// The Java level the module's classes target: 25 for the engine side, 17 for the code a Java 17
  /// game version must load. The compiler is always the Java 25 toolchain with `--release`.
  public abstract Property<Integer> getJavaLevel();

  /// True for the sync-mod modules built against one game version: the only modules allowed to
  /// depend on Minecraft or Fabric, and the only ones without a `module-info.java`.
  public abstract Property<Boolean> getVersionModule();
}
