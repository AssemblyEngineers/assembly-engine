package org.assemblyengine.sync.protocol;

import java.util.List;

/// The last line of a stream answer, which says how the stream went: an object whose only member is
/// `end`. A stream with no end frame failed.
public sealed interface StreamEnd permits StreamEnd.Complete, StreamEnd.Failed {
  /// The count of data frames the mod wrote before the end frame.
  long frames();

  /// The end frame as canonical JSON.
  byte[] toBytes();

  /// Reads the bytes of an end frame, which are canonical JSON. It takes every frame the schema
  /// does, including one the mod would never write, because the one who reads a stream judges the
  /// frame against what arrived and a reader that refused it would hide that judgment.
  static Parsed<StreamEnd> read(byte[] body) {
    return Node.parse(body, Readers::streamEnd);
  }

  /// The end frame of a stream that broke while reading a box, which names the box after the frames
  /// written and no other place.
  ///
  /// @param frames the count of data frames written, which is also the index of the box
  /// @param message a sentence for a person, not empty, holding no coordinate
  static StreamEnd fault(long frames, String message) {
    var places = List.<Place>of(new Place.Member("/boxes/" + frames));
    return new Failed(frames, new Failure(Code.FAULT, message, places, 0));
  }

  /// The end frame of a stream the server stopped, which names no place.
  ///
  /// @param frames the count of data frames written
  /// @param message a sentence for a person, not empty, holding no coordinate
  static StreamEnd stopped(long frames, String message) {
    return new Failed(frames, new Failure(Code.STOPPED, message, List.of(), 0));
  }

  /// Every box was read and has its frame.
  ///
  /// @param frames the count of data frames written
  record Complete(long frames) implements StreamEnd {
    /// Refuses a negative count.
    public Complete {
      Rules.atLeast(frames, 0, "/end/frames");
    }

    @Override
    public byte[] toBytes() {
      return Out.bytes(Writers.streamEnd(this));
    }
  }

  /// The stream failed after the mod began to answer.
  ///
  /// @param frames the count of data frames written, which is also the index of the box the failure
  ///   arose in
  /// @param failure why it failed
  record Failed(long frames, Failure failure) implements StreamEnd {
    /// Refuses a negative count.
    public Failed {
      Rules.atLeast(frames, 0, "/end/frames");
    }

    @Override
    public byte[] toBytes() {
      return Out.bytes(Writers.streamEnd(this));
    }
  }

  /// Why a stream failed, with the shape of a refusal's body.
  ///
  /// @param code the cause
  /// @param message a sentence for a person, not empty, holding no coordinate
  /// @param places where it arose: a chunk or a member of the request body; at most 64
  /// @param unlisted the count of places beyond those listed
  record Failure(Code code, String message, List<Place> places, long unlisted) {
    /// Refuses an empty message, more than 64 places, a negative unlisted count and a place that is
    /// not a chunk or a member.
    public Failure {
      places = List.copyOf(places);
      Rules.shape(message, places, unlisted);
      for (int i = 0; i < places.size(); i++) {
        if (!(places.get(i) instanceof Place.InChunk || places.get(i) instanceof Place.Member)) {
          throw Violation.at("/places/" + i, "must be a chunk or a member");
        }
      }
    }
  }

  /// The cause of a failure after the 200.
  enum Code {
    /// The mod broke an invariant of its own, or an operation on storage failed.
    FAULT,
    /// The server began to stop while a box was read.
    STOPPED
  }
}
