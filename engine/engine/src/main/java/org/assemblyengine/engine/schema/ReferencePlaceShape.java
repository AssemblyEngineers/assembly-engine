package org.assemblyengine.engine.schema;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.ReferencePlace.Path;
import org.assemblyengine.extension.api.ReferencePlace.Target;

/// The same finite path check applies to a registration and to retained metadata. Follow
/// declarations only to the depth of the path, even when the kinds refer back to each other.
public final class ReferencePlaceShape {
  private ReferencePlaceShape() {}

  /// Only the declaration facts needed to check a path.
  public record Field(String name, String type, boolean optional, List<Field> fields) {}

  /// A component's requirements determine the scope of every step, including nested references.
  public static boolean fits(
      String owner,
      String identity,
      List<Path> inputs,
      Set<String> reach,
      List<Field> fields,
      Function<Target, Optional<List<Field>>> kinds,
      Function<String, List<Field>> settings) {
    return !identity.isBlank()
        && !inputs.isEmpty()
        && new Scope(owner, reach, kinds, settings)
            .matches(owner, fields, inputs, Location.ELEMENT);
  }

  /// Settings are available at an element, outside its records.
  private enum Location {
    ELEMENT,
    RECORD
  }

  /// The owner fixes the available components, even through several references.
  private record Scope(
      String owner,
      Set<String> reach,
      Function<Target, Optional<List<Field>>> kinds,
      Function<String, List<Field>> settings) {
    /// A name has just one meaning within each projection.
    private boolean matches(
        String component, List<Field> fields, List<Path> paths, Location location) {
      var names = new LinkedHashSet<String>();
      for (var path : paths) {
        if (!names.add(path.name()) || (location == Location.RECORD && path.setting()))
          return false;
        var declared = path.setting() ? settings.apply(component) : fields;
        var field = declared.stream().filter(f -> f.name().equals(path.name())).findFirst();
        if (field.isEmpty() || !matchesField(component, field.orElseThrow(), path)) return false;
      }
      return true;
    }

    /// Only references and records can have children.
    private boolean matchesField(String component, Field field, Path path) {
      Member.Type type = path.type();
      if (!type.name().equals(field.type())
          || type == Member.Type.DATA_FILE
          || (path.omissionAllowed() && !field.optional())
          || (path.emptyAllowed() && !list(type))) return false;
      if (type == Member.Type.ELEMENT || type == Member.Type.ELEMENTS) {
        return reference(path);
      }
      if (path.target().isPresent()) return false;
      if (type == Member.Type.RECORDS) {
        return !path.setting()
            && !path.children().isEmpty()
            && matches(component, field.fields(), path.children(), Location.RECORD);
      }
      return path.children().isEmpty();
    }

    /// A reference can reach only a declared kind in the owner's closure.
    private boolean reference(Path path) {
      if (path.setting() || path.target().isEmpty()) return false;
      var target = path.target().orElseThrow();
      if (!target.component().equals(owner) && !reach.contains(target.component())) return false;
      var members = kinds.apply(target);
      return members.isPresent()
          && matches(target.component(), members.orElseThrow(), path.children(), Location.ELEMENT);
    }
  }

  /// Only these member types can carry a present but empty list.
  private static boolean list(Member.Type type) {
    return type == Member.Type.INTEGERS
        || type == Member.Type.POSITIONS
        || type == Member.Type.ELEMENTS
        || type == Member.Type.RECORDS;
  }
}
