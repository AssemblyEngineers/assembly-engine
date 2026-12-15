package org.assemblyengine.authoring.api;

/// An absolute handle position in thousandths of a block. The least corner of cell `[2, 3, 4]` is
/// at `[2000, 3000, 4000]` in these units.
///
/// @param x the east-west coordinate, increasing east
/// @param y the height coordinate, increasing up
/// @param z the north-south coordinate, increasing south
public record Point(long x, long y, long z) {}
