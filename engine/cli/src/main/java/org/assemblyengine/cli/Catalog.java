package org.assemblyengine.cli;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.EngineFault;

/// The finding catalog the tool carries: a copy of the contract's `findings.json`, made when the
/// tool is built and kept in the same package as this class, so that what `ae explain` prints is
/// the same in every directory.
final class Catalog {
  private static final String RESOURCE = "findings.json";

  private Catalog() {}

  /// One entry of the catalog, as the file holds it.
  record Entry(
      String code,
      String name,
      String owner,
      String severity,
      boolean downgradable,
      List<String> causes,
      String message,
      String remedy,
      String explanation,
      String example) {
    /// Copies the causes.
    Entry {
      causes = List.copyOf(causes);
    }
  }

  /// The entry of a code in the catalog the tool carries, or empty when the catalog has none.
  static Optional<Entry> find(String code) {
    return find(code, carried(RESOURCE));
  }

  /// The entry of a code in the given bytes of a catalog, or empty when the catalog has none. A
  /// catalog that cannot be read, or an entry that lacks a member, is a broken tool, never a
  /// problem in the command line, so each way it fails is an engine fault.
  static Optional<Entry> find(String code, byte[] catalog) {
    JsonValue found = parse(catalog).members().get(code);
    if (found == null) {
      return Optional.empty();
    }
    if (!(found instanceof JsonObject entry)) {
      throw new EngineFault(
          "catalog-entry-is-an-object", "the entry of " + code + " is not an object");
    }

    return Optional.of(
        new Entry(
            code,
            text(entry, "name"),
            text(entry, "owner"),
            text(entry, "severity"),
            downgradable(entry),
            causes(entry),
            text(entry, "message"),
            text(entry, "remedy"),
            text(entry, "explanation"),
            text(entry, "example")));
  }

  /// The bytes of the catalog as the tool carries them, under the given resource name.
  static byte[] carried(String resource) {
    try (InputStream stream = Catalog.class.getResourceAsStream(resource)) {
      if (stream == null) {
        throw new EngineFault("catalog-is-carried", "the tool carries no " + resource);
      }
      return stream.readAllBytes();
    } catch (IOException e) {
      throw new EngineFault("catalog-is-readable", resource + " cannot be read", e);
    }
  }

  /// The members of a catalog, which is a JSON object of entries.
  private static JsonObject parse(byte[] catalog) {
    return switch (CanonicalJson.readValue(catalog)) {
      case ReadResult.Accepted(JsonObject entries) -> entries;
      case ReadResult.Accepted _ ->
          throw new EngineFault("catalog-is-an-object", RESOURCE + " is not an object");
      case ReadResult.Refused(var reason) ->
          throw new EngineFault("catalog-is-json", RESOURCE + " cannot be read: " + reason);
    };
  }

  /// The downgradable flag of an entry, which the catalog's schema requires to be a boolean.
  private static boolean downgradable(JsonObject entry) {
    if (entry.members().get("downgradable") instanceof JsonBoolean flag) {
      return flag == JsonBoolean.TRUE;
    }
    throw new EngineFault("catalog-entry-has-members", "an entry has no downgradable flag");
  }

  /// A text member of an entry, which the catalog's schema requires every entry to have.
  private static String text(JsonObject entry, String member) {
    if (entry.members().get(member) instanceof JsonString(var value)) {
      return value;
    }
    throw new EngineFault("catalog-entry-has-members", "an entry has no text member " + member);
  }

  /// The cause kinds of an entry, in the order the file lists them.
  private static List<String> causes(JsonObject entry) {
    if (!(entry.members().get("causes") instanceof JsonArray(var elements))) {
      throw new EngineFault("catalog-entry-has-members", "an entry has no causes");
    }
    return elements.stream().map(Catalog::cause).toList();
  }

  /// One cause kind of an entry.
  private static String cause(JsonValue element) {
    if (element instanceof JsonString(var value)) {
      return value;
    }
    throw new EngineFault("catalog-entry-has-members", "a cause is not text");
  }
}
