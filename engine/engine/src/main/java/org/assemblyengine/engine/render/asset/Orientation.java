package org.assemblyengine.engine.render.asset;

/// How the block state file turns a model it selects: the `x` and `y` of its variant or its
/// multipart `apply`, in degrees, and whether the textures stay where they are (`uvlock`). A value
/// the file does not give is 0 and `false`.
///
/// @param x the rotation about the x axis in degrees, as the file gives it
/// @param y the rotation about the y axis in degrees, as the file gives it
/// @param uvlock whether the textures are locked to the world when the model turns
public record Orientation(int x, int y, boolean uvlock) {}
