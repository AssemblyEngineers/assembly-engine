package org.assemblyengine.engine.schema;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.PeerPlace;

/// A bound has the same meaning in a live registration and in a restored binding.
public final class PeerPlaceShape {
  private PeerPlaceShape() {}

  /// Checks the declared roles against the kind's member types and optionality.
  public static boolean fits(PeerPlace place, List<Member> members) {
    var types = new TreeMap<String, String>();
    var optional = new TreeSet<String>();
    for (var member : members) {
      String name = member.name().text();
      types.put(name, member.type().name());
      if (member.presence() == Member.Presence.OPTIONAL) optional.add(name);
    }
    return fits(place, types, optional);
  }

  /// A triple and a list may both use INTEGERS. Their role determines how the value is read.
  public static boolean fits(PeerPlace place, Map<String, String> types, Set<String> optional) {
    return all(place.geometry(), types, List.of("BOX", "POSITIONS", "INTEGERS"))
        && all(place.distances(), types, List.of("INTEGER", "INTEGERS"))
        && all(place.coveredReferences(), types, List.of("ELEMENT", "ELEMENTS"))
        && place.omittedAsZero().stream()
            .allMatch(name ->
                optional.contains(name.text()) && "INTEGERS".equals(types.get(name.text())));
  }

  private static boolean all(List<Name> names, Map<String, String> types, List<String> allowed) {
    return names.stream().allMatch(name -> allowed.contains(types.getOrDefault(name.text(), "")));
  }
}
