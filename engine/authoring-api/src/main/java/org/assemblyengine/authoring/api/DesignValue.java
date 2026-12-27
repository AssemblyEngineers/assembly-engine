package org.assemblyengine.authoring.api;

import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// A written member or record field of a [DesignRow]. Only the selected declaration tells whether a
/// word is a choice, a local name or an element name.
///
/// @since 0.2.13
public sealed interface DesignValue {
  /// An integer.
  ///
  /// @param value the signed integer
  record IntegerValue(long value) implements DesignValue {}

  /// An exact number.
  ///
  /// @param value the number in lowest terms
  record NumberValue(Rational value) implements DesignValue {
    /// Requires an exact value.
    public NumberValue {
      Objects.requireNonNull(value);
    }
  }

  /// One word.
  ///
  /// @param value the written word
  record Word(Name value) implements DesignValue {
    /// Requires a name.
    public Word {
      Objects.requireNonNull(value);
    }
  }

  /// The names of an element list, in design order.
  ///
  /// @param values the names, including repetitions
  record Words(List<Name> values) implements DesignValue {
    /// Copies the names.
    public Words {
      values = List.copyOf(values);
    }
  }

  /// The integers of a list, in design order.
  ///
  /// @param values the integers, including repetitions
  record Integers(List<Long> values) implements DesignValue {
    /// Copies the integers.
    public Integers {
      values = List.copyOf(values);
    }
  }

  /// The positions of a list, in design order.
  ///
  /// @param values the written positions
  record Positions(List<Position> values) implements DesignValue {
    /// Copies the positions.
    public Positions {
      values = List.copyOf(values);
    }
  }

  /// A box with its two corners.
  ///
  /// @param value the inclusive box
  record BoxValue(Box value) implements DesignValue {
    /// Requires a box.
    public BoxValue {
      Objects.requireNonNull(value);
    }
  }

  /// A resource id.
  ///
  /// @param value the written id
  record ResourceId(String value) implements DesignValue {
    /// Requires an id.
    public ResourceId {
      Objects.requireNonNull(value);
    }
  }

  /// The records in design order, each holding its written fields in name order.
  ///
  /// @param values the records with their omitted fields left out
  record Records(List<Map<Name, DesignValue>> values) implements DesignValue {
    /// Copies each record and the list.
    public Records {
      values = values.stream().map(DesignValue::ordered).toList();
    }
  }

  /// A name is ASCII, so comparing the text gives code point order.
  private static Map<Name, DesignValue> ordered(Map<Name, DesignValue> values) {
    var sorted = new TreeMap<Name, DesignValue>(Comparator.comparing(Name::text));
    sorted.putAll(Map.copyOf(values));
    return Collections.unmodifiableMap(sorted);
  }
}
