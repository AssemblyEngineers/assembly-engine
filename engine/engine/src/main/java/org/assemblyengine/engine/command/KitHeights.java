package org.assemblyengine.engine.command;

import java.util.Optional;
import org.assemblyengine.canonical.json.JsonObject;

/// A kit height query, in the forms used by the command and the workspace.
public record KitHeights(JsonObject json, String text) {
  /// A project-relative path and optional open text, registry selection and exact request.
  public record Query(
      String path,
      Optional<String> text,
      Optional<DigestPrefix> registry,
      Optional<Request> request) {}

  /// The role and the number as the caller supplied them.
  public record Request(String role, String height) {}
}
