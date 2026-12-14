/// What the kernel knows of a world, apart from the engine that plans against it: a snapshot's
/// tiles and the content they give a cell, the read down a column for ground, and the physical
/// rules over the cells a plan writes. It reads no file and loads no extension code, so code
/// outside the engine can reason about a world with the engine's own rules.
module org.assemblyengine.world {
  requires transitive org.assemblyengine.extension.api;
  requires transitive org.assemblyengine.sync.protocol;
  requires org.assemblyengine.canonical.json;

  exports org.assemblyengine.world;
  exports org.assemblyengine.world.physics;
  exports org.assemblyengine.world.snapshot;
}
