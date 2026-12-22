package org.assemblyengine.engine.editor;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/// One change to the design that a solve proposes beside its solved file. A member value is in
/// design file syntax. A design file is named relative to the site, and none means the file that
/// holds the solved element.
public sealed interface DesignChange {
  /// The name of the block the change writes or deletes.
  ///
  /// @param solved the name of the solved element
  String block(String solved);

  /// What a refusal calls the change.
  ///
  /// @param solved the name of the solved element
  String label(String solved);

  /// Sets members of the solved element.
  record Members(Map<String, String> values) implements DesignChange {
    /// Copies the values.
    public Members {
      values = Map.copyOf(values);
    }

    /// The solved element's block.
    @Override
    public String block(String solved) {
      return solved;
    }

    /// Names the element whose members change.
    @Override
    public String label(String solved) {
      return "member edits of " + solved;
    }
  }

  /// Adds an element of a component's kind.
  record NewElement(
      String component, String kind, String name, Map<String, String> values, Optional<String> file)
      implements DesignChange {
    /// Copies the values and checks the parts.
    public NewElement {
      Objects.requireNonNull(component, "a new element needs its component");
      Objects.requireNonNull(kind, "a new element needs its kind");
      Objects.requireNonNull(name, "a new element needs its name");
      values = Map.copyOf(values);
      Objects.requireNonNull(file, "a new element needs its file, which can be empty");
    }

    /// The new element's block.
    @Override
    public String block(String solved) {
      return name;
    }

    /// Names the element to add.
    @Override
    public String label(String solved) {
      return "new " + kind + " " + name;
    }
  }

  /// Adds or updates a protection that lets the solved element through.
  record Guard(String name, EditorResult.Box box, Optional<String> file) implements DesignChange {
    /// Checks the parts.
    public Guard {
      Objects.requireNonNull(name, "a guard needs its name");
      Objects.requireNonNull(box, "a guard needs its box");
      Objects.requireNonNull(file, "a guard needs its file, which can be empty");
    }

    /// The protection's block.
    @Override
    public String block(String solved) {
      return name;
    }

    /// Names the protection.
    @Override
    public String label(String solved) {
      return "protection " + name;
    }
  }

  /// Deletes a protection that lets the solved element through.
  record RemoveGuard(String name) implements DesignChange {
    /// Checks the name.
    public RemoveGuard {
      Objects.requireNonNull(name, "a removed guard needs its name");
    }

    /// The protection's block.
    @Override
    public String block(String solved) {
      return name;
    }

    /// Names the protection to delete.
    @Override
    public String label(String solved) {
      return "removal of protection " + name;
    }
  }
}
