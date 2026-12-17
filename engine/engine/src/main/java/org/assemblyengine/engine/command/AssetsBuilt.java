package org.assemblyengine.engine.command;

/// An asset archive that was written.
///
/// @param entries the count of entries of the archive, its manifest included
/// @param path the path the archive was written to, as the command line gave it
/// @param sha256 the fingerprint of the archive's bytes, `sha256:` and 64 hexadecimal digits
public record AssetsBuilt(int entries, String path, String sha256) {}
