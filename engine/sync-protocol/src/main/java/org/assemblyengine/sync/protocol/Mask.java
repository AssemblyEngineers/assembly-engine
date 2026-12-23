package org.assemblyengine.sync.protocol;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.assemblyengine.canonical.json.JsonValue;

/// What equality ignores for a block, and what a write keeps of a cell that holds it: the
/// properties and payload tags the game owns, the properties it predicts, and the blocks this block
/// may become without a write.
///
/// @param properties the game-owned properties, none repeated; a write keeps the cell's values
/// @param fields payload tag paths, each the names from the root compound down; the first name is
///   never `id`, `x`, `y` or `z`, which a payload does not hold; none repeated
/// @param transition the blocks this block may become without a write, none repeated
/// @param predicted the properties the game works out from the blocks around the cell, which a
///   write states, none repeated and none also in `properties`
public record Mask(
    List<String> properties,
    List<List<String>> fields,
    List<String> transition,
    List<String> predicted) {
  private static final List<String> MEMBERS = List.of("fields", "properties", "transition");
  private static final List<String> OPTIONAL_MEMBERS = List.of("predicted");
  private static final List<String> NOT_IN_A_PAYLOAD = List.of("id", "x", "y", "z");

  /// Refuses a property that is not a name, a path that is empty or starts with a tag a payload
  /// does not hold, a transition that is not a resource location, any repeated element, and a
  /// predicted property that `properties` names too.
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
    predicted = List.copyOf(predicted);
    Rules.names(predicted, "/predicted");
    Rules.distinct(predicted, "/predicted");
    // A set, since a body may name as many properties as its size allows.
    var owned = Set.copyOf(properties);
    for (int i = 0; i < predicted.size(); i++) {
      if (owned.contains(predicted.get(i))) {
        throw Violation.at("/predicted/" + i, "must not name a property `properties` names");
      }
    }
  }

  /// A mask that predicts no property.
  public Mask(List<String> properties, List<List<String>> fields, List<String> transition) {
    this(properties, fields, transition, List.of());
  }

  /// This mask with other properties, and the same payload tags and transitions.
  ///
  /// @param owned the game-owned properties
  /// @param worked the predicted properties
  /// @return the mask
  public Mask withProperties(List<String> owned, List<String> worked) {
    return new Mask(owned, fields, transition, worked);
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

  /// The mask as the object the wire holds. A mask that predicts nothing has no `predicted`, so it
  /// has the bytes a server of protocol 0.2.0 takes.
  JsonValue toJson() {
    Out.Members members =
        Out.members()
            .put("properties", Out.array(properties, Out::string))
            .put("fields", Out.array(fields, path -> Out.array(path, Out::string)))
            .put("transition", Out.array(transition, Out::string));
    if (!predicted.isEmpty()) {
      members.put("predicted", Out.array(predicted, Out::string));
    }
    return members.build();
  }

  /// Reads a mask from its object.
  static Mask read(Node node) {
    node.object(MEMBERS, OPTIONAL_MEMBERS);

    List<String> properties = strings(node.member("properties"));
    var fields = new ArrayList<List<String>>();
    for (Node path : node.member("fields").array()) {
      fields.add(strings(path));
    }
    List<String> transition = strings(node.member("transition"));
    List<String> predicted = predicted(node);

    return node.build(() -> new Mask(properties, fields, transition, predicted));
  }

  /// The `predicted` of the object, which names at least one property when it is there, so that a
  /// mask has one form.
  private static List<String> predicted(Node node) {
    if (!node.has("predicted")) {
      return List.of();
    }

    Node member = node.member("predicted");
    List<String> names = strings(member);
    member.build(() -> {
      Rules.sizeBetween(names, 1, Integer.MAX_VALUE, "");
      return names;
    });

    return names;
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
