package org.assemblyengine.engine.registry;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.reader.Refusal;
import org.jspecify.annotations.Nullable;

/// What a jar's `component.json` says about it, read before the registry checks the jar: the id it
/// names and the components it requires. The jar is read only through the steps that make it a zip
/// file, so a jar the registry refuses for any later rule still says what it is.
///
/// @param id the `id` member
/// @param requires the ids of the `requires` member in its order, none when the member is missing
///   or is not an array of strings
/// @param minimumVersions the declared string minima, subject to the registry's full checks
/// @param floor whether a provider floor is present
/// @param authoringLevel the `api` of the `authoring` member, if it is a string of a level's form
public record JarDeclaration(
    String id,
    List<String> requires,
    Map<String, String> minimumVersions,
    boolean floor,
    Optional<String> authoringLevel) {
  /// A declaration without release constraints or an authoring part.
  public JarDeclaration(String id, List<String> requires) {
    this(id, requires, Map.of(), false, Optional.empty());
  }

  private static final String COMPONENT_FILE = "component.json";

  /// The outer manifest release, when the archive supplies a valid one.
  public static Optional<String> release(byte[] jar) {
    if (!(Zip.steps(jar) instanceof Reading.Accepted<Zip.Entries> entries)) {
      return Optional.empty();
    }
    try {
      return Jar.archive(entries.value().names(), entries.value().data())
          .release()
          .filter(value -> ComponentVersion.parse(value).isPresent());
    } catch (Abort ignored) {
      return Optional.empty();
    }
  }

  /// The declaration of a jar, or nothing when the bytes are no zip file, the zip file has no
  /// `component.json`, or its value is not an object with a string `id`.
  public static Optional<JarDeclaration> read(byte[] jar) {
    return switch (inspect(jar)) {
      case Reading.Accepted<JarDeclaration> accepted -> Optional.of(accepted.value());
      case Reading.Refused<JarDeclaration> _ -> Optional.empty();
    };
  }

  /// Preserve a member-specific refusal even when the descriptor cannot supply a component id.
  public static Reading<JarDeclaration> inspect(byte[] jar) {
    if (!(Zip.steps(jar) instanceof Reading.Accepted<Zip.Entries> entries)) {
      return notAComponent();
    }

    byte[] file = entries.value().data().get(COMPONENT_FILE);
    ReadResult result;
    try {
      if (file == null) return notAComponent();
      result = descriptor(file);
    } catch (Abort abort) {
      return new Reading.Refused<>(abort.refusal());
    }

    if (!(result instanceof ReadResult.Accepted read)
        || !(read.value() instanceof JsonObject object)
        || !(object.members().get("id") instanceof JsonString id)) {
      return notAComponent();
    }
    var versions = new TreeMap<String, String>();
    if (object.members().get("minimumVersions") instanceof JsonObject minima) {
      minima
          .members()
          .forEach((key, value) -> {
            if (value instanceof JsonString text
                && ComponentVersion.parse(text.value()).isPresent()) {
              versions.put(key, text.value());
            }
          });
    }
    return new Reading.Accepted<>(
        new JarDeclaration(
            id.value(),
            requires(object.members().get("requires")),
            Map.copyOf(versions),
            object.members().containsKey("compatibleSince"),
            authoringLevel(object.members().get("authoring"))));
  }

  /// The name of the entry that keeps a jar from being read as a zip file, when one entry does.
  public static Optional<String> unreadableEntry(byte[] jar) {
    return Zip.unreadable(jar);
  }

  private static Reading<JarDeclaration> notAComponent() {
    return new Reading.Refused<>(new Refusal(Cause.NOT_A_COMPONENT));
  }

  /// The full reader and the initial add pass use the same duplicate-key check.
  static ReadResult descriptor(byte[] file) {
    return CanonicalJson.readValue(
        file,
        member -> {
          if (member.equals("minimumVersions") || member.equals("compatibleSince")) {
            throw new Abort(
                new Refusal(
                    Cause.INVALID_MEMBERS,
                    "component.json /"
                        + member
                        + " contains a duplicate key. Declare each key once."));
          }
        });
  }

  /// Whether selection must account for a release constraint.
  public boolean constrained() {
    return floor || !minimumVersions.isEmpty();
  }

  /// The declaration is read before the registry checks the jar, and of a jar the registry does not
  /// judge, so a string that is no level is left to its finding.
  private static Optional<String> authoringLevel(@Nullable JsonValue member) {
    return member instanceof JsonObject part
            && part.members().get("api") instanceof JsonString api
            && Jar.LEVEL.matcher(api.value()).matches()
        ? Optional.of(api.value())
        : Optional.empty();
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
