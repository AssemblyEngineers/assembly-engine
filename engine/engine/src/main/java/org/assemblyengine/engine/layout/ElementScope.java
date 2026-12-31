package org.assemblyengine.engine.layout;

import org.assemblyengine.extension.api.Name;

/// Resolves element identities within one assembly. Published extensions continue to use the local
/// segment, while persisted identities and world-level selectors require both.
public final class ElementScope {
  private final String assembly;
  private final String prefix;

  /// Reserve the shared namespace before qualifying any references.
  private ElementScope(String assembly) {
    this.assembly = new Name(assembly).text();
    if (assembly.equals("shared")) {
      throw new IllegalArgumentException("The assembly name shared is reserved.");
    }
    prefix = assembly + ".";
  }

  /// Uses the given assembly's name as the only permitted qualifier.
  public static ElementScope of(String assembly) {
    return new ElementScope(assembly);
  }

  /// Resolve only a typed element reference, in the namespace of its bound owner.
  public static String reference(String owner, String name) {
    int dot = owner.indexOf('.');
    return dot < 0 ? name : of(owner.substring(0, dot)).qualify(name);
  }

  /// The assembly that supplies local names.
  public String assembly() {
    return assembly;
  }

  /// Accepts a local name or a full name in this assembly.
  public String local(String name) {
    String local = name.startsWith(prefix) ? name.substring(prefix.length()) : name;
    return new Name(local).text();
  }

  /// Returns the full name for either spelling in this assembly.
  public String qualify(String name) {
    return prefix + local(name);
  }

  /// Checks an identity that must already carry its assembly.
  public String requireFull(String name) {
    if (!name.startsWith(prefix)) {
      throw new IllegalArgumentException("Expected a full element name in assembly " + assembly);
    }
    local(name);
    return name;
  }
}
