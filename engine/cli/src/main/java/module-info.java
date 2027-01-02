/// The `ae` command line.
module org.assemblyengine.cli {
  requires org.assemblyengine.authoring;
  requires org.assemblyengine.canonical.json;
  requires org.assemblyengine.engine;
  requires org.assemblyengine.logging;
  requires org.assemblyengine.lsp;
  requires org.assemblyengine.serve;
  requires info.picocli;
  requires java.net.http;
  requires jdk.management;
  requires static org.jspecify;

  // Picocli builds the commands, binds their options and reads their converters by reflection.
  opens org.assemblyengine.cli to
      info.picocli;
}
