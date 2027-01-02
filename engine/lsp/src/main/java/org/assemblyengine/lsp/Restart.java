package org.assemblyengine.lsp;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.workspace.BoundSnapshot;
import org.assemblyengine.workspace.CheckpointCodec;
import org.assemblyengine.workspace.EditorContext;
import org.assemblyengine.workspace.OpenBuffers;
import org.assemblyengine.workspace.Workspace;

/// The workspace seed and diagnostic paths retained across a compile process restart.
record Restart(Workspace.Seed seed, Set<String> published) {
  Restart {
    published = Set.copyOf(published);
  }

  /// The restart a seed holds, or empty for the first process.
  static Optional<Restart> read(JsonValue seed) {
    if (seed instanceof JsonNull) {
      return Optional.empty();
    }
    JsonObject value = object(seed);
    var buffers = new LinkedHashMap<String, OpenBuffers.Buffer>();
    for (JsonValue buffer : array(value, "buffers")) {
      JsonObject read = object(buffer);
      String path = text(read, "path");
      var contents = new OpenBuffers.Buffer(integer(read, "version"), text(read, "text"));
      if (buffers.containsKey(path)) {
        throw refused("repeats buffer path `" + path + "`");
      }
      buffers.put(path, contents);
    }

    int compile = integer(value, "compile");
    var capture = nullable(value, "retained");
    var retained = capture.filter(CheckpointCodec::supported).map(CheckpointCodec::read);
    // The old identity must not suppress the rebuild from the open buffers and current inputs.
    var blocked =
        capture.isPresent() && retained.isEmpty()
            ? Optional.<String>empty()
            : nullable(value, "blocked").map(Restart::string);
    Set<String> awaiting = texts(value, "awaiting");
    var context = nullable(value, "context").map(Restart::readContext);
    Set<String> published = texts(value, "published");
    if (!buffers.keySet().containsAll(awaiting)) {
      throw refused("awaits text for a buffer that is not open");
    }

    var workspace = new Workspace.Seed(compile, retained, blocked, buffers, awaiting, context);
    return Optional.of(new Restart(workspace, published));
  }

  /// An accepted open buffer: its path, version and text.
  static JsonObject buffer(String path, OpenBuffers.Buffer buffer) {
    return new JsonObject(
        Map.of(
            "path", new JsonString(path),
            "text", new JsonString(buffer.text()),
            "version", new JsonInteger(buffer.version())));
  }

  /// Each input's selector and origin, and the accepted context generation.
  static JsonObject context(EditorContext.Selection selection) {
    return new JsonObject(
        Map.of(
            "generation", new JsonInteger(selection.generation()),
            "registry", slot(selection.registry()),
            "snapshot", slot(selection.snapshot())));
  }

  /// A complete retained bound checkpoint.
  static JsonObject snapshot(BoundSnapshot snapshot) {
    return CheckpointCodec.write(snapshot);
  }

  /// An input's selection, or null for none.
  private static JsonValue slot(EditorContext.Slot slot) {
    return switch (slot) {
      case EditorContext.Empty _ -> JsonNull.NULL;
      case EditorContext.Chosen chosen ->
          new JsonObject(
              Map.of(
                  "origin", new JsonString(chosen.origin().name().toLowerCase(Locale.ROOT)),
                  "selector", new JsonString(chosen.selector().digits())));
    };
  }

  /// Restores the accepted context without selecting new inputs.
  private static EditorContext.Selection readContext(JsonValue value) {
    JsonObject context = object(value);
    return new EditorContext.Selection(
        readSlot(member(context, "snapshot")),
        readSlot(member(context, "registry")),
        integer(context, "generation"));
  }

  /// Restores an input selection without resolving its selector.
  private static EditorContext.Slot readSlot(JsonValue value) {
    if (value instanceof JsonNull) {
      return new EditorContext.Empty();
    }
    JsonObject slot = object(value);
    return new EditorContext.Chosen(
        new DigestPrefix(text(slot, "selector")),
        EditorContext.Origin.valueOf(text(slot, "origin").toUpperCase(Locale.ROOT)));
  }

  /// A member the seed must have.
  private static JsonValue member(JsonObject object, String name) {
    JsonValue value = object.members().get(name);
    if (value == null) {
      throw refused("has no `" + name + "`");
    }
    return value;
  }

  private static Optional<JsonValue> nullable(JsonObject object, String name) {
    JsonValue value = member(object, name);
    return value instanceof JsonNull ? Optional.empty() : Optional.of(value);
  }

  /// A value that must be an object.
  private static JsonObject object(JsonValue value) {
    if (value instanceof JsonObject object) {
      return object;
    }
    throw refused("holds something other than an object where one belongs");
  }

  /// A member that must be an array.
  private static List<JsonValue> array(JsonObject object, String name) {
    if (member(object, name) instanceof JsonArray array) {
      return array.elements();
    }
    throw refused("holds something other than an array where one belongs");
  }

  private static Set<String> texts(JsonObject object, String name) {
    var texts = new LinkedHashSet<String>();
    array(object, name).forEach(value -> texts.add(string(value)));
    return texts;
  }

  private static String text(JsonObject object, String name) {
    return string(member(object, name));
  }

  /// A value that must be a string.
  private static String string(JsonValue value) {
    if (value instanceof JsonString(String text)) {
      return text;
    }
    throw refused("holds something other than a string where one belongs");
  }

  /// A member that must be an integer an `int` holds.
  private static int integer(JsonObject object, String name) {
    if (member(object, name) instanceof JsonInteger(long number)
        && number >= Integer.MIN_VALUE
        && number <= Integer.MAX_VALUE) {
      return (int) number;
    }
    throw refused("holds something other than a 32-bit integer where one belongs");
  }

  private static IllegalStateException refused(String what) {
    return new IllegalStateException("the seed the front handed over " + what);
  }
}
