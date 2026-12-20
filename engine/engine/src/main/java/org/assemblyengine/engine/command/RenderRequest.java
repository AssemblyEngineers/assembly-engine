package org.assemblyengine.engine.command;

/// What a render is asked to draw.
///
/// @param planId the plan's id in full
/// @param assets the path of the asset archive, as the command line gave it
/// @param view the name of the view to draw
/// @param image the image kind to draw
/// @param camera where the eye moves from the view's own pose, which is none for the default camera
public record RenderRequest(
    String planId, String assets, String view, ImageKind image, RenderCamera camera) {
  /// A request for the view's own pose.
  public RenderRequest(String planId, String assets, String view, ImageKind image) {
    this(planId, assets, view, image, RenderCamera.DEFAULT);
  }
}
