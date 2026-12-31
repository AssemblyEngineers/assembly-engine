/// The engine: compiling designs into plans and applying them. It exports the package whose
/// `Engine` runs operations for the command line, and the vocabularies for its callers: `core`, the
/// findings and failures every area shares; `command`, the requests and results of the operations;
/// `editor`, what an editor gets from one compile; and `solve`, the captured world and inputs a
/// solver reads. `layout` describes an opened world, `history` reports work awaiting settlement,
/// and `world` offers explicit conversion and recovery. Every other package is internal. Scene
/// requests and results use canonical JSON values, so a module that reads the engine reads
/// canonical JSON too. A solver's lowering takes the forms of the extension API, which such a
/// module reads as well.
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
  exports org.assemblyengine.engine.history;
  exports org.assemblyengine.engine.layout;
  exports org.assemblyengine.engine.solve;
  exports org.assemblyengine.engine.world;
}
