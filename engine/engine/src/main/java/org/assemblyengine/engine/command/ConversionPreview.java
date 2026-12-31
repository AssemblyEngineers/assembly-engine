package org.assemblyengine.engine.command;

import org.assemblyengine.canonical.json.JsonObject;

/// The canonical result and display totals from the same inventory. The list of created paths alone
/// cannot distinguish a restored empty directory from a file.
public record ConversionPreview(JsonObject result, int createdFiles, long stagingBytes) {}
