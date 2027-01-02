package org.assemblyengine.engine.editor;

import java.util.List;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.schema.Forms;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Socket;

/// One checked opening, including an empty socket. Only the identity and word providers cross
/// registrations. The two sides can use unrelated interfaces for the same socket.
public record SocketFacts(String owner, Name name, Map<Name, String> providers) {
  /// A missing capture requires replay. A checked batch can contain no openings at all.
  public record Batch(Optional<List<SocketFacts>> openings) {
    public static final Batch UNAVAILABLE = new Batch(Optional.empty());

    /// Keep the registration order independently of the caller.
    public Batch {
      openings = openings.map(List::copyOf);
    }

    /// Retain the checked openings of one owner for a captured component.
    public Batch forOwner(String owner) {
      return new Batch(
          openings.map(
              facts -> facts.stream().filter(socket -> socket.owner().equals(owner)).toList()));
    }

    /// Use the checked opening from the same registration as the declaration.
    public SocketFacts find(Socket<?> socket) {
      return openings.orElseThrow().stream()
          .filter(entry -> entry.owner.equals(socket.component()) && entry.name.equals(socket.name()))
          .findFirst().orElseThrow();
    }
  }

  /// Each word belongs to exactly one component in a successful registration.
  public SocketFacts {
    Objects.requireNonNull(owner, "a socket needs an owner");
    Objects.requireNonNull(name, "a socket needs a name");
    var ordered = new TreeMap<Name, String>(Comparator.comparing(Name::text, CodePointOrder.INSTANCE));
    ordered.putAll(providers);
    providers = Collections.unmodifiableMap(ordered);
    if (!Forms.COMPONENT_ID.matcher(owner).matches()
        || providers.values().stream().anyMatch(id -> !Forms.COMPONENT_ID.matcher(id).matches())) {
      throw new IllegalArgumentException("a socket needs component ids");
    }
  }

  /// The words in the order shared by binding and completion.
  public List<String> words() {
    return providers.keySet().stream().map(Name::text).toList();
  }

  /// Read a projected member or field's socket facts, if present.
  public static Optional<SocketFacts> from(JsonObject facts) {
    JsonValue value = facts.members().get("socket");
    if (value == null) return Optional.empty();
    if (!(value instanceof JsonObject(var socket))
        || !(socket.get("owner") instanceof JsonString(String owner))
        || !(socket.get("name") instanceof JsonString(String name))
        || !(socket.get("offers") instanceof JsonArray(var offers))) {
      throw new IllegalArgumentException("invalid socket declaration");
    }
    var providers = new LinkedHashMap<Name, String>();
    for (var offer : offers) {
      if (!(offer instanceof JsonObject(var row))
          || !(row.get("word") instanceof JsonString(String word))
          || !(row.get("provider") instanceof JsonString(String provider))) {
        throw new IllegalArgumentException("invalid socket offer");
      }
      providers.put(new Name(word), provider);
    }
    var result = new SocketFacts(owner, new Name(name), providers);
    if (!result.wire().equals(value)) throw new IllegalArgumentException("invalid socket offers");
    return Optional.of(result);
  }

  /// The editor needs the provider alongside each offered word.
  public JsonObject wire() {
    var offers = providers.entrySet().stream().<JsonValue>map(entry ->
        new JsonObject(Map.of("word", new JsonString(entry.getKey().text()),
            "provider", new JsonString(entry.getValue())))).toList();
    return new JsonObject(Map.of("owner", new JsonString(owner), "name", new JsonString(name.text()),
        "offers", new JsonArray(offers)));
  }

  /// A missing word has no inferred provider.
  public String unsupported(String word) {
    return "The word " + word + " is unavailable in " + owner + "'s " + name.text() + " socket. "
        + alternatives();
  }

  /// An empty socket leaves no selection.
  public String alternatives() {
    if (providers.isEmpty()) return "No component offers a word yet.";
    return "Choose " + providers.entrySet().stream()
        .map(entry -> entry.getKey().text() + " from " + entry.getValue())
        .collect(Collectors.joining(", ")) + ".";
  }
}
