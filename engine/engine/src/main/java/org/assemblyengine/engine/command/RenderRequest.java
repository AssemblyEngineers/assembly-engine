package org.assemblyengine.engine.command;

/// What a render is asked to draw.
///
/// @param planId the plan's id in full
/// @param assets the path of the asset archive, as the command line gave it
/// @param view the name of the view to draw
/// @param image the image kind to draw
public record RenderRequest(String planId, String assets, String view, ImageKind image) {}
