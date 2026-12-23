package org.assemblyengine.engine.command;

import java.util.regex.Pattern;

/// The resource locations accepted by the saved engine files.
public final class ResourceLocation {
  private static final Pattern FORM = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");

  /// The most characters a resource location holds, its namespace and colon included.
  public static final int MAX_LENGTH = 256;

  private ResourceLocation() {}

  /// Tests a namespaced resource location, such as a dimension or block id.
  public static boolean isValid(String text) {
    return text != null && text.length() <= MAX_LENGTH && FORM.matcher(text).matches();
  }
}
