package org.assemblyengine.authoring.api;

/// A position of the site in thousandths of a block, so the corner of cell `[x, y, z]` with the
/// least coordinates is `[1000x, 1000y, 1000z]`. It is absolute, in the site's coordinates.
///
/// @param x the x in thousandths of a block
/// @param y the y in thousandths of a block
/// @param z the z in thousandths of a block
public record Point(long x, long y, long z) {}
