package org.assemblyengine.extension.api.space.lines;

import org.assemblyengine.extension.api.space.Path;

/// A cell of a path's line at an offset, and the corner it is of: the corner of the piece of the
/// line whose walk gave it, by its index in the path's corners. A piece along a leg is of the
/// corner the leg ends at, and an arc of the corner it rounds; a segment of a segmented path is of
/// the corner it ends at.
///
/// @param cell the cell and the side it faces
/// @param corner the index of the corner the cell is of
public record LineCell(Path.Cell cell, int corner) {}
