/// The API extensions implement to give element kinds their meaning. The lines a path lays, with
/// the corner each cell is of, are the engine's alone: a component reads a path's cells through
/// `Path`.
module org.assemblyengine.extension.api {
  exports org.assemblyengine.extension.api;
  exports org.assemblyengine.extension.api.kit;
  exports org.assemblyengine.extension.api.lowering;
  exports org.assemblyengine.extension.api.read;
  exports org.assemblyengine.extension.api.report;
  exports org.assemblyengine.extension.api.rule;
  exports org.assemblyengine.extension.api.space;
  exports org.assemblyengine.extension.api.space.lines to
      org.assemblyengine.engine;
}
