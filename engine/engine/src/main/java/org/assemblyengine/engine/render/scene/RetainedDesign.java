package org.assemblyengine.engine.render.scene;

import java.util.LinkedHashMap;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.editor.LazyDesign;
import org.assemblyengine.engine.editor.RetainedCompile;
import org.assemblyengine.engine.editor.SceneReply;

/// The design cells of the retained compile a scene request asked for by its identity, or the
/// refusal of a request that cannot read them.
sealed interface RetainedDesign {
  /// The compile asked for is the retained one, and it lowered its elements.
  ///
  /// @param compile the retained compile, whose status a result copies
  /// @param cells its design cells, worked out when first read
  record Found(RetainedCompile.Bound compile, LazyDesign cells) implements RetainedDesign {}

  /// The request cannot read design cells.
  ///
  /// @param reply the refusal the request answers with
  record Refused(SceneReply.Refused reply) implements RetainedDesign {}

  /// The version of each open buffer a compile read, by path, as a result gives them.
  static JsonValue versions(RetainedCompile.Bound compile) {
    var versions = new LinkedHashMap<String, JsonValue>();
    compile.versions().forEach((path, version) -> versions.put(path, new JsonInteger(version)));

    return new JsonObject(versions);
  }

  /// The design cells of the compile whose identity a request of `method` gave. A session where no
  /// compile has bound, and a retained compile that bound but did not lower its elements, have no
  /// design cells to give; an identity other than the retained compile's is content that was
  /// modified, whether or not the retained compile lowered.
  static RetainedDesign of(RetainedCompile retained, String asked, String method) {
    return switch (retained) {
      case RetainedCompile.None _ -> new Refused(SceneReply.refusal(Cause.NO_DESIGN, method));
      case RetainedCompile.Bound bound when !bound.identity().equals(asked) ->
          new Refused(SceneReply.modified());
      case RetainedCompile.Unknown unknown when !unknown.identity().equals(asked) ->
          new Refused(SceneReply.modified());
      case RetainedCompile.Unknown _ -> new Refused(SceneReply.modified());
      case RetainedCompile.Bound bound ->
          bound
              .design()
              .<RetainedDesign>map(cells -> new Found(bound, cells))
              .orElseGet(() -> new Refused(SceneReply.refusal(Cause.NO_DESIGN, method)));
    };
  }
}
