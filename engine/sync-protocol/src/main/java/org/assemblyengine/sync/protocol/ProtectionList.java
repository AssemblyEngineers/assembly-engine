package org.assemblyengine.sync.protocol;

import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.canonical.json.JsonValue;

/// The body of `PUT /v1/protections` and of its 200 answer: the boxes of one site that no
/// transaction may write and the list's version.
///
/// A body may give a box whose `min` exceeds its `max`; the mod refuses such a box, and [#inverted]
/// names each one, so that the refusal can name them all rather than the first.
///
/// @param site the site whose list this is, as its client names it
/// @param protections the boxes, in the order the body gives them
/// @param version the list's version, at least 1
public record ProtectionList(String site, List<Box> protections, long version) {
  private static final List<String> MEMBERS = List.of("protections", "site", "version");

  /// Refuses a site that is empty or over 4096 characters, and a version below 1.
  public ProtectionList {
    protections = List.copyOf(protections);
    Rules.siteId(site, "/site");
    Rules.atLeast(version, 1, "/version");
  }

  /// The member `/protections/i` of each box whose `min` exceeds its `max` on an axis, in the order
  /// of the list.
  public List<Place> inverted() {
    var places = new ArrayList<Place>();
    for (int i = 0; i < protections.size(); i++) {
      if (protections.get(i).inverted()) {
        places.add(new Place.Member("/protections/" + i));
      }
    }
    return List.copyOf(places);
  }

  /// The list as the object the wire holds.
  JsonValue toJson() {
    return Out.members()
        .put("protections", Out.array(protections, Box::toJson))
        .put("site", Out.string(site))
        .put("version", Out.integer(version))
        .build();
  }

  /// The list as canonical JSON.
  public byte[] toBytes() {
    return Out.bytes(toJson());
  }

  /// Reads the bytes of a protection list, which are canonical JSON.
  public static Parsed<ProtectionList> read(byte[] body) {
    return Node.parse(body, ProtectionList::read);
  }

  /// Reads a protection list from its object.
  static ProtectionList read(Node node) {
    node.object(MEMBERS, List.of());

    var boxes = new ArrayList<Box>();
    for (Node box : node.member("protections").array()) {
      boxes.add(Box.read(box));
    }
    String site = node.member("site").string();
    long version = node.member("version").integer();

    return node.build(() -> new ProtectionList(site, boxes, version));
  }
}
