package org.assemblyengine.sync.protocol;

import java.util.ArrayList;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonValue;

/// Converters to JSON of the wire models that are sealed interfaces. They live here for the reason
/// [Readers] does: a method of a public interface is public, and the JSON values are not part of
/// this module's public API, because the module requires canonical JSON without `transitive`.
final class Writers {
  private Writers() {}

  /// A content as its object, with a payload when it has one.
  static JsonValue content(Content content) {
    var members =
        Out.members()
            .put("block", Out.string(content.block()))
            .put("properties", Out.object(content.properties(), Out::string));
    content.optionalPayload().ifPresent(data -> members.put("payload", Out.string(data)));
    return members.build();
  }

  /// A place as its object, with the one member that names its kind. Java 17 has no pattern
  /// matching in switch, so the sealed kinds are taken apart with instanceof.
  static JsonValue place(Place place) {
    if (place instanceof Place.AtCell at) {
      return Out.members().put("cell", at.cell().toJson()).build();
    }
    if (place instanceof Place.InChunk in) {
      return Out.members().put("chunk", in.chunk().toJson()).build();
    }
    if (place instanceof Place.Member member) {
      return Out.members().put("member", Out.string(member.member())).build();
    }
    if (place instanceof Place.Parameter parameter) {
      return Out.members().put("parameter", Out.string(parameter.parameter())).build();
    }
    throw new IllegalStateException("the writer has no case for " + place.getClass().getName());
  }

  /// A scratch box as its object, or null when the server has none.
  static JsonValue scratchBox(ScratchBox box) {
    if (box instanceof Box present) {
      return present.toJson();
    }
    return JsonNull.NULL;
  }

  /// An end frame as its object, with the failure when the stream failed.
  static JsonValue streamEnd(StreamEnd end) {
    var inner = Out.members().put("frames", Out.integer(end.frames()));
    if (end instanceof StreamEnd.Failed failed) {
      StreamEnd.Failure failure = failed.failure();
      inner
          .put("outcome", Out.string("failed"))
          .put(
              "failure",
              Out.members()
                  .put("code", Out.wire(failure.code()))
                  .put("message", Out.string(failure.message()))
                  .put("places", Out.array(failure.places(), Writers::place))
                  .put("unlisted", Out.integer(failure.unlisted()))
                  .build());
    } else {
      inner.put("outcome", Out.string("complete"));
    }
    return Out.members().put("end", inner.build()).build();
  }

  /// Runs as the flat array of a palette index and a count for each.
  private static JsonValue runs(SnapshotRuns runs) {
    var flat = new ArrayList<JsonValue>();
    for (int i = 0; i < runs.size(); i++) {
      flat.add(Out.integer(runs.paletteIndex(i)));
      flat.add(Out.integer(runs.count(i)));
    }
    return new JsonArray(flat);
  }

  /// The biomes of a chunk as their object.
  private static JsonValue biomes(Biomes biomes) {
    return Out.members()
        .put("palette", Out.array(biomes.palette(), Out::string))
        .put("runs", runs(biomes.runData()))
        .build();
  }

  /// A chunk of a snapshot as its object: the palette and flat runs of an `ok` chunk, with its
  /// biomes when it has them, or its status.
  static JsonValue snapshotChunk(SnapshotChunk chunk) {
    if (chunk instanceof SnapshotChunk.Ok ok) {
      var members =
          Out.members()
              .put("chunk", ok.chunk().toJson())
              .put("status", Out.string("ok"))
              .put("palette", Out.array(ok.palette(), Writers::content))
              .put("runs", runs(ok.runData()));
      ok.biomes().ifPresent(biomes -> members.put("biomes", biomes(biomes)));
      return members.build();
    }
    if (chunk instanceof SnapshotChunk.Missing missing) {
      return Out.members()
          .put("chunk", missing.chunk().toJson())
          .put("status", Out.wire(missing.status()))
          .build();
    }
    throw new IllegalStateException("the writer has no case for " + chunk.getClass().getName());
  }
}
