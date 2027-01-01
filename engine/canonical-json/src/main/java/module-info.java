/// Canonical JSON, fingerprints, the one code point comparator and strict UTF-8 decoding, shared by
/// `sync-protocol`, `engine`, `cli`, `sync-core` and `sync-mod-1.20.1`, so that every module writes
/// and compares the same bytes.
module org.assemblyengine.canonical.json {
  requires static org.jspecify;

  exports org.assemblyengine.canonical.json;
}
