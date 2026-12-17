/// The version-free sync mod core: everything except the game version binding.
module org.assemblyengine.sync.core {
  requires org.assemblyengine.canonical.json;
  requires transitive org.assemblyengine.sync.protocol;
  requires jdk.httpserver;
  requires static org.jspecify;

  exports org.assemblyengine.sync.core;
  exports org.assemblyengine.sync.core.game;
}
