package org.assemblyengine.sync.protocol;

import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.canonical.json.JsonValue;

/// What equality ignores for a block: the properties and payload tags the game owns, and the blocks
/// this block may become without a write.
///
/// @param properties the game-owned properties, none repeated
/// @param fields payload tag paths, each the names from the root compound down; the first name is
///   never `id`, `x`, `y` or `z`, which a payload does not hold; none repeated
/// @param transition the blocks this block may become without a write, none repeated
public record Mask(List<String> properties, List<List<String>> fields, List<String> transition) {
  private static final List<String> MEMBERS = List.of("fields", "properties", "transition");
  private static final List<String> NOT_IN_A_PAYLOAD = List.of("id", "x", "y", "z");

  /// Refuses a property that is not a name, a path that is empty or starts with a tag a payload
  /// does not hold, a transition that is not a resource location, and any repeated element.
  public Mask {
    properties = List.copyOf(properties);
    Rules.names(properties, "/properties");
    Rules.distinct(properties, "/properties");
    var paths = new ArrayList<List<String>>();
    for (int i = 0; i < fields.size(); i++) {
      paths.add(path(fields.get(i), "/fields/" + i));
    }
    fields = List.copyOf(paths);
    Rules.distinct(fields, "/fields");
    transition = List.copyOf(transition);
    for (int i = 0; i < transition.size(); i++) {
      Rules.resourceId(transition.get(i), "/transition/" + i);
    }
    Rules.distinct(transition, "/transition");
  }

  /// One payload tag path: at least one name, none empty, the first not one a payload lacks.
  private static List<String> path(List<String> names, String at) {
    Rules.sizeBetween(names, 1, Integer.MAX_VALUE, at);
    for (int i = 0; i < names.size(); i++) {
      Rules.nonEmpty(names.get(i), at + "/" + i);
    }
    if (NOT_IN_A_PAYLOAD.contains(names.get(0))) {
      throw Violation.at(at + "/0", "must not be a tag a payload does not hold");
    }
    return List.copyOf(names);
  }

  /// The mask as the object the wire holds.
  JsonValue toJson() {
    return Out.members()
        .put("properties", Out.array(properties, Out::string))
        .put("fields", Out.array(fields, path -> Out.array(path, Out::string)))
        .put("transition", Out.array(transition, Out::string))
        .build();
  }

  /// Reads a mask from its object.
  static Mask read(Node node) {
    node.object(MEMBERS, List.of());

    List<String> properties = strings(node.member("properties"));
    var fields = new ArrayList<List<String>>();
    for (Node path : node.member("fields").array()) {
      fields.add(strings(path));
    }
    List<String> transition = strings(node.member("transition"));

    return node.build(() -> new Mask(properties, fields, transition));
  }

  /// The strings of an array node, in order.
  private static List<String> strings(Node node) {
    var strings = new ArrayList<String>();
    for (Node element : node.array()) {
      strings.add(element.string());
    }
    return strings;
  }
}
