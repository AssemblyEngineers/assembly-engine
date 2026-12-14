/// The worker's core: it reads the authoring parts of a load with the registry's rules, gives each
/// a class loader of its own, constructs and registers their entries, and calls their tools and
/// solvers one call at a time. It speaks no protocol.
module org.assemblyengine.authoring {
  requires transitive org.assemblyengine.authoring.api;
  requires transitive org.assemblyengine.engine;
  requires transitive org.assemblyengine.canonical.json;
  requires static org.jspecify;

  exports org.assemblyengine.authoring;
}
