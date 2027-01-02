package org.assemblyengine.extension.api;

import java.util.regex.Pattern;

/// The same component ID spelling applies to every declaration that names an owner.
final class ComponentIds {
  private static final Pattern COMPONENT =
      Pattern.compile("[a-z][a-z0-9_]*+(?:\\.[a-z][a-z0-9_]*+)*+");

  private ComponentIds() {}

  static boolean valid(String component) {
    return COMPONENT.matcher(component).matches();
  }
}
