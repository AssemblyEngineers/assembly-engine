/// The language server command's protocol and server implementation.
module org.assemblyengine.lsp {
  requires transitive org.assemblyengine.engine;
  requires org.assemblyengine.workspace;
  requires transitive org.assemblyengine.canonical.json;

  exports org.assemblyengine.lsp;
}
