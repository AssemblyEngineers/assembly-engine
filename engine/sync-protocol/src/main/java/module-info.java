/// The wire protocol between the engine and the sync mod, with no game dependency.
module org.assemblyengine.sync.protocol {
  requires org.assemblyengine.canonical.json;

  exports org.assemblyengine.sync.protocol;
}
