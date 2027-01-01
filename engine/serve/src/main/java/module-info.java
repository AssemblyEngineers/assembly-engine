/// The front process of `ae serve`: it reads the client, gives the compile process, the worker and
/// the client a queue each, starts and ends the two child processes, and relays their messages. It
/// speaks the language server's protocol through the interfaces its caller supplies.
module org.assemblyengine.serve {
  requires org.assemblyengine.workspace;
  requires transitive org.assemblyengine.engine;
  requires transitive org.assemblyengine.canonical.json;
  requires org.slf4j;
  requires static org.jspecify;

  exports org.assemblyengine.serve;
}
