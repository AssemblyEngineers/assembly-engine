package org.assemblyengine.engine.editor;

import java.util.Optional;
import org.assemblyengine.canonical.json.JsonObject;

/// What a kit's text reads as for an editor: the kit, or its findings.
///
/// @param kit the kit as `kit.schema.json` has it, empty for a text with a finding
/// @param findings the findings in their order, none for a text that reads, as the result of a
///   compile that ran no check and holds the text alone, so that a finding is explained and placed
///   the way a published one is
public record KitRead(Optional<JsonObject> kit, EditorResult findings) {}
