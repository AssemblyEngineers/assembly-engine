package org.assemblyengine.engine.editor;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;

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
  ///
  /// @param values the values, by member
  /// @param refusal why the caller already refuses these values, or nothing; a reason found in the
  ///   values themselves comes first
  record Members(Map<String, String> values, String refusal) implements DesignChange {
    /// Copies the values in code point order of member, since member names are ASCII, so that which
    /// of several reasons a refusal gives does not change from run to run.
    public Members {
      Objects.requireNonNull(refusal, "member edits need their refusal, which can be empty");
      values = Collections.unmodifiableMap(new TreeMap<>(values));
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
      Objects.requireNonNull(file, "a new element needs its file, which can be empty");
      values = Collections.unmodifiableMap(new TreeMap<>(values));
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

  /// Adds or updates a protection that lets the solved element through, and the further elements it
  /// names, each once.
  record Guard(String name, EditorResult.Box box, Optional<String> file, List<String> allows)
      implements DesignChange {
    /// Checks and copies the parts.
    public Guard {
      Objects.requireNonNull(name, "a guard needs its name");
      Objects.requireNonNull(box, "a guard needs its box");
      Objects.requireNonNull(file, "a guard needs its file, which can be empty");
      allows = List.copyOf(allows);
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
