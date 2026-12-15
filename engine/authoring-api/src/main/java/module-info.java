/// The API for extension tools that edit elements and solvers that compute solved data.
///
/// Tools and solvers use extension API types to read captured element values and data files.
/// Feature and facet reads require a plan and throw [IllegalStateException] in authoring callbacks.
module org.assemblyengine.authoring.api {
  requires transitive org.assemblyengine.extension.api;

  exports org.assemblyengine.authoring.api;
  exports org.assemblyengine.authoring.kernel to
      org.assemblyengine.authoring;
}
