package org.assemblyengine.extension.api;

/// What a component's entry class implements: an extension or a block pack, as the engine loads it
/// from a locked jar. The engine constructs the entry once, with its public constructor that takes
/// no argument, and calls [#register] once.
public interface Component {
  /// Registers what the component adds to the kernel. The registry is the only way into the kernel,
  /// and it accepts registrations only during this call.
  ///
  /// @param registry where the component registers
  void register(Registry registry);
}
