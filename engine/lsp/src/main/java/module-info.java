/// The language server command's protocol and server implementation.
module org.assemblyengine.lsp {
  requires transitive org.assemblyengine.engine;
  requires org.assemblyengine.workspace;
  requires transitive org.assemblyengine.canonical.json;
  requires org.slf4j;

  exports org.assemblyengine.lsp;
}
