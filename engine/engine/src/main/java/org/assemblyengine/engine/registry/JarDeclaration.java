package org.assemblyengine.engine.registry;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.reader.Reading;
import org.jspecify.annotations.Nullable;

/// What a jar's `component.json` says about it, read before the registry checks the jar: the id it
/// names and the components it requires. The jar is read only through the steps that make it a zip
/// file, so a jar the registry refuses for any later rule still says what it is.
///
/// @param id the `id` member
/// @param requires the ids of the `requires` member in its order, none when the member is missing
///   or is not an array of strings
/// @param constrained whether release constraints can affect selection
public record JarDeclaration(String id, List<String> requires, boolean constrained) {
  /// A declaration without release constraints.
  public JarDeclaration(String id, List<String> requires) {
    this(id, requires, false);
  }

  private static final String COMPONENT_FILE = "component.json";

  /// The declaration of a jar, or nothing when the bytes are no zip file, the zip file has no
  /// `component.json`, or its value is not an object with a string `id`.
  public static Optional<JarDeclaration> read(byte[] jar) {
    if (!(Zip.steps(jar) instanceof Reading.Accepted<Zip.Entries> entries)) {
      return Optional.empty();
    }

    byte[] file = entries.value().data().get(COMPONENT_FILE);
    if (file == null || !(CanonicalJson.readValue(file) instanceof ReadResult.Accepted read)) {
      return Optional.empty();
    }

    if (!(read.value() instanceof JsonObject object)
        || !(object.members().get("id") instanceof JsonString id)) {
      return Optional.empty();
    }
    boolean constrained =
        object.members().containsKey("compatibleSince")
            || (object.members().get("minimumVersions") instanceof JsonObject minima
                && !minima.members().isEmpty());
    return Optional.of(
        new JarDeclaration(id.value(), requires(object.members().get("requires")), constrained));
  }

  /// The strings of the `requires` member, or none when it is not an array of strings.
  private static List<String> requires(@Nullable JsonValue member) {
    if (!(member instanceof JsonArray array)) {
      return List.of();
    }

    var ids = new ArrayList<String>();
    for (JsonValue element : array.elements()) {
      if (!(element instanceof JsonString id)) {
        return List.of();
      }
      ids.add(id.value());
    }
    return List.copyOf(ids);
  }
}
