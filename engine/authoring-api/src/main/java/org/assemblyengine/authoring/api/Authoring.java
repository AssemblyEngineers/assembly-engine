package org.assemblyengine.authoring.api;

/// Entry point for a component's authoring part. When loading the part, the engine invokes its
/// public no-argument constructor and calls [#register(AuthoringRegistry)] once on the instance.
public interface Authoring {
  /// Registers the component's tools and solvers during this call.
  ///
  /// @param registry the component's registry, which closes when this call ends
  void register(AuthoringRegistry registry);
}
