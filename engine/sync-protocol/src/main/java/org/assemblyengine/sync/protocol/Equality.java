package org.assemblyengine.sync.protocol;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/// When two cell contents are the same, and what a write keeps of the cell it replaces, by the
/// masks of one transaction.
///
/// The mask of a block names what the game owns (properties and payload tags) and the blocks it may
/// become without a write, and equality ignores all of it. A block with no entry has an empty mask.
/// The mod's core writes by it, and the engine's fidelity sampling compares a readback by it, so
/// both use this one.
public final class Equality {
  private static final Mask EMPTY = new Mask(List.of(), List.of(), List.of());

  private final Map<String, Mask> masks;

  /// Equality by the masks of one transaction.
  ///
  /// @param masks the mask of each block that has one, by block id
  public Equality(Map<String, Mask> masks) {
    this.masks = Map.copyOf(masks);
  }

  private Mask maskOf(String block) {
    return masks.getOrDefault(block, EMPTY);
  }

  /// Whether the two contents are equal: the same block, or each block's mask lists the other under
  /// `transition`; equal properties once the properties either mask names are removed; and equal
  /// payloads, or none, once the tags either mask names are removed.
  ///
  /// @param a one content
  /// @param b the other
  /// @return whether they are equal
  public boolean equal(Content a, Content b) {
    Mask maskA = maskOf(a.block());
    Mask maskB = maskOf(b.block());
    boolean sameBlock =
        a.block().equals(b.block())
            || (maskA.transition().contains(b.block()) && maskB.transition().contains(a.block()));
    if (!sameBlock) {
      return false;
    }

    List<String> hidden = concat(maskA.properties(), maskB.properties());
    if (!visible(a.properties(), hidden).equals(visible(b.properties(), hidden))) {
      return false;
    }

    return payloadsEqual(a, b, concat(maskA.fields(), maskB.fields()));
  }

  /// What is written when a cell holding `current` is to hold `write`: when both are the same
  /// block, the cell keeps its own value of each property and payload tag that block's mask names,
  /// and otherwise the content is written as it is.
  ///
  /// @param current what the cell holds
  /// @param write what the transaction writes there
  /// @return what is written
  public Content carriedForward(Content current, Content write) {
    if (!current.block().equals(write.block())) {
      return write;
    }
    Mask mask = maskOf(write.block());
    var properties = new LinkedHashMap<>(write.properties());
    for (String name : mask.properties()) {
      if (current.properties().containsKey(name)) {
        properties.put(name, current.properties().get(name));
      }
    }

    return carriedPayload(current, write, mask.fields())
        .<Content>map(payload -> new Content.WithPayload(write.block(), properties, payload))
        .orElseGet(() -> new Content.Plain(write.block(), properties));
  }

  /// The payload to write: the written one with the tags the mask names taken from the cell's
  /// payload, when both have one.
  private static Optional<String> carriedPayload(
      Content current, Content write, List<List<String>> fields) {
    if (write.optionalPayload().isEmpty() || current.optionalPayload().isEmpty()) {
      return write.optionalPayload();
    }
    Nbt.Compound kept = tree(current);
    Nbt.Compound written = tree(write);
    return Optional.of(Nbt.encode(Nbt.carried(written, kept, fields)));
  }

  /// Whether the payloads are both absent, or both present and equal without the masked tags.
  private static boolean payloadsEqual(Content a, Content b, List<List<String>> fields) {
    if (a.optionalPayload().isPresent() != b.optionalPayload().isPresent()) {
      return false;
    }
    if (a.optionalPayload().isEmpty()) {
      return true;
    }
    return Nbt.without(tree(a), fields).equals(Nbt.without(tree(b), fields));
  }

  /// The payload of a content as a tree. A payload that does not parse is a broken invariant, since
  /// the mod checks every payload at acceptance. A caller that compares content a server answered,
  /// which is only checked as base64, takes a payload that is not NBT out first, as the engine's
  /// comparisons do.
  private static Nbt.Compound tree(Content content) {
    String payload = content.optionalPayload().orElseThrow();
    return Nbt.parse(payload)
        .orElseThrow(
            () -> new IllegalStateException("a payload of " + content.block() + " is not NBT"));
  }

  private static Map<String, String> visible(Map<String, String> properties, List<String> hidden) {
    var shown = new LinkedHashMap<>(properties);
    shown.keySet().removeAll(hidden);
    return shown;
  }

  private static <T> List<T> concat(List<T> first, List<T> second) {
    var both = new ArrayList<>(first);
    both.addAll(second);
    return both;
  }
}
