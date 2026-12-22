/// The engine: compiling designs into plans and applying them. It exports the package whose
/// `Engine` runs every operation the command line has, and four vocabularies for its callers:
/// `core`, the findings and failures every area shares; `command`, the requests and results of the
/// operations; `editor`, what an editor gets from one compile; and `solve`, the captured world and
/// inputs a solver reads. Every other package is internal. The parameters and results of the scene
/// requests are canonical JSON values, so a module that reads the engine reads canonical JSON too.
/// A solver's lowering takes the forms of the extension API, which such a module reads as well.
module org.assemblyengine.engine {
  requires transitive org.assemblyengine.extension.api;
  requires transitive org.assemblyengine.canonical.json;
  requires org.assemblyengine.sync.protocol;
  requires org.assemblyengine.world;
  requires java.net.http;
  requires static org.jspecify;

  exports org.assemblyengine.engine;
  exports org.assemblyengine.engine.command;
  exports org.assemblyengine.engine.core;
  exports org.assemblyengine.engine.editor;
  exports org.assemblyengine.engine.solve;
}
