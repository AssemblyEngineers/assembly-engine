package org.assemblyengine.sync.protocol;

import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonValue;

/// The protection lists a server holds, one for each site that published one, as the mod keeps them
/// in a file of its journal directory. The file is the mod's own and no client reads it.
///
/// @param lists the lists, ascending by the code points of their sites, so that a site has one
public record ProtectionLists(List<ProtectionList> lists) {
  private static final List<String> MEMBERS = List.of("lists");

  /// Refuses lists that are not in strictly ascending order of their sites.
  public ProtectionLists {
    lists = List.copyOf(lists);
    for (int i = 1; i < lists.size(); i++) {
      if (CodePointOrder.INSTANCE.compare(lists.get(i - 1).site(), lists.get(i).site()) >= 0) {
        throw Violation.at("/lists/" + i + "/site", "must come after the site before it");
      }
    }
  }

  /// The lists as the object the file holds.
  JsonValue toJson() {
    return Out.members().put("lists", Out.array(lists, ProtectionList::toJson)).build();
  }

  /// The lists as canonical JSON.
  public byte[] toBytes() {
    return Out.bytes(toJson());
  }

  /// Reads the bytes of the file, which are canonical JSON.
  public static Parsed<ProtectionLists> read(byte[] file) {
    return Node.parse(file, ProtectionLists::read);
  }

  /// Reads the lists from the file's object.
  private static ProtectionLists read(Node node) {
    node.object(MEMBERS, List.of());

    var lists = new ArrayList<ProtectionList>();
    for (Node list : node.member("lists").array()) {
      lists.add(ProtectionList.read(list));
    }

    return node.build(() -> new ProtectionLists(lists));
  }
}
