package org.assemblyengine.build.fixtures;

import java.util.Map;
import java.util.TreeMap;
import tools.jackson.databind.JsonNode;

/// Indexes the places a refusal can name by their first appearance in the canonical request.
final class RequestPlaceRanks {
  private final Map<String, Integer> members = new TreeMap<>();
  private final Map<String, Integer> cells = new TreeMap<>();
  private final Map<String, Integer> chunks = new TreeMap<>();

  RequestPlaceRanks(JsonNode body) {
    rankNodes(body, "");
    rankTransactionPlaces(body.path("units"));
  }

  boolean hasMember(String pointer) {
    return members.containsKey(pointer);
  }

  boolean hasCell(JsonNode position) {
    return cells.containsKey(position.toString());
  }

  // A place the body never names has no rank and cannot affect ordering of the other places.
  Integer rankOf(JsonNode place) {
    if (place.has("member")) {
      return members.get(place.get("member").stringValue());
    }
    if (place.has("cell")) {
      return cells.get(place.get("cell").toString());
    }
    if (place.has("chunk")) {
      return chunks.get(place.get("chunk").toString());
    }
    return null;
  }

  private void rankNodes(JsonNode node, String pointer) {
    members.put(pointer, members.size());
    if (node.isObject()) {
      for (Map.Entry<String, JsonNode> member : node.properties()) {
        rankNodes(member.getValue(), pointer + "/" + SyncProtocolFixtures.escape(member.getKey()));
      }
    } else if (node.isArray()) {
      for (int i = 0; i < node.size(); i++) {
        rankNodes(node.get(i), pointer + "/" + i);
      }
    }
  }

  private void rankTransactionPlaces(JsonNode units) {
    // Cells and chunks share the rank of the first cell node naming them, so they can be
    // compared with JSON pointers even when a refusal mixes place types.
    for (int i = 0; units.isArray() && i < units.size(); i++) {
      JsonNode unit = units.get(i);
      for (int j = 0; j < unit.size(); j++) {
        JsonNode at = unit.path(j).path("at");
        if (!FixtureChunk.hasHorizontalCoordinates(at)) {
          continue;
        }
        int rank = members.get("/units/" + i + "/" + j);
        FixtureChunk chunk = FixtureChunk.containing(at.get(0).asLong(), at.get(2).asLong());
        cells.putIfAbsent(at.toString(), rank);
        chunks.putIfAbsent(chunk.json(), rank);
      }
    }
  }
}
