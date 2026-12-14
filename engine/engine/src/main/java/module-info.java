/// The engine: compiling designs into plans and applying them. It exports the package whose
/// `Engine` runs every operation the command line has, and `core`, the findings and failures every
/// area shares; every other package is internal. The parameters and results of the scene requests
/// are canonical JSON values, so a module that reads the engine reads canonical JSON too.
module org.assemblyengine.engine {
  requires org.assemblyengine.extension.api;
  requires transitive org.assemblyengine.canonical.json;
  requires org.assemblyengine.sync.protocol;
  requires org.assemblyengine.world;
  requires java.net.http;
  requires static org.jspecify;

  exports org.assemblyengine.engine;
  exports org.assemblyengine.engine.core;
}
