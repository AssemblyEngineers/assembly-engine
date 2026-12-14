package org.assemblyengine.authoring.api;

/// The entry of an authoring part. The worker constructs the part's entry class once, with its
/// public constructor that takes no argument, and calls [#register] once.
public interface Authoring {
  /// Declares the part's tools and solvers. The registry refuses every declaration once this
  /// returns.
  ///
  /// @param registry what the part declares its tools and solvers to
  void register(AuthoringRegistry registry);
}
