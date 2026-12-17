package org.assemblyengine.engine.editor;

import java.util.List;

/// What an editor compile of some buffers would read, captured from files alone: no component is
/// loaded, so no component's code runs.
///
/// @param inputs the identity records of the inputs, as a bound snapshot's identity has them, but
///   for the data files a design names and the site lacks, which only binding against the
///   components' kinds can tell
/// @param parsed a result holding the effective design sources and the lock and jars alone, with no
///   finding, no metadata of a component and no bound model, from which editor queries answer by a
///   tolerant parse and the kernel's knowledge
public record EditorCapture(List<EditorResult.Input> inputs, EditorResult parsed) {
  public EditorCapture {
    inputs = List.copyOf(inputs);
  }
}
