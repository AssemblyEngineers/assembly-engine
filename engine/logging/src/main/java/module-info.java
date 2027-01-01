/// Writes the lines that code logs through SLF4J to files in the user's log folder. It knows
/// nothing of the engine, since Assembly Studio compiles a copy of this source.
module org.assemblyengine.logging {
  requires transitive org.slf4j;
  requires static org.jspecify;

  exports org.assemblyengine.logging;

  provides org.slf4j.spi.SLF4JServiceProvider with
      org.assemblyengine.logging.LogProvider;
}
