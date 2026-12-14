/// The protocol-free core of an editor session: its open buffers, its context, the scheduling of
/// its compiles, and the snapshot identity and cell runs of its last bound compile.
module org.assemblyengine.workspace {
  requires transitive org.assemblyengine.engine;
  requires org.assemblyengine.canonical.json;
  requires static org.jspecify;

  exports org.assemblyengine.workspace;
}
