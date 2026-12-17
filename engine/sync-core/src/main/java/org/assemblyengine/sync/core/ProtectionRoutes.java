package org.assemblyengine.sync.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.sync.core.game.GameAccess;
import org.assemblyengine.sync.protocol.Box;
import org.assemblyengine.sync.protocol.Info;
import org.assemblyengine.sync.protocol.Parsed;
import org.assemblyengine.sync.protocol.Place;
import org.assemblyengine.sync.protocol.ProtectionList;
import org.assemblyengine.sync.protocol.Refusal;
import org.assemblyengine.sync.protocol.RefusalCode;

/// The route `PUT /v1/protections` of the sync protocol, which replaces the protection list of the
/// site the body names and leaves the lists of other sites as they are.
///
/// The refusals are checked in this order: a body over 64 MiB, a body that is not a protection
/// list, a parameter the route does not take, a box whose min exceeds its max, a box in a dimension
/// the server lacks, a running transaction, and a stale version. A parameter the route does not
/// take breaks the wire format as a body member would, so it is checked after the body is known to
/// be canonical JSON.
final class ProtectionRoutes {
  private final GameAccess game;
  private final Transactions transactions;

  /// Serves the protection list of a game's transactions.
  ProtectionRoutes(GameAccess game, Transactions transactions) {
    this.game = game;
    this.transactions = transactions;
  }

  /// Answers a replacement of the protection list.
  Reply replace(Request request, Query query) {
    if (request.body().remaining() > TransactionRoutes.MAX_BODY_BYTES) {
      return Refusals.of(RefusalCode.BODY_TOO_LARGE, "The body is larger than 64 MiB.");
    }
    Parsed<ProtectionList> parsed = ProtectionList.read(request.bodyBytes());
    if (parsed instanceof Parsed.Invalid<ProtectionList> invalid) {
      Refusal refusal = invalid.refusal();
      return Refusals.of(refusal.code(), refusal.message(), refusal.places());
    }

    Optional<Reply> mismatch = query.mismatch(Map.of());
    if (mismatch.isPresent()) {
      return mismatch.get();
    }

    ProtectionList list = ((Parsed.Accepted<ProtectionList>) parsed).value();
    List<Place> inverted = list.inverted();
    if (!inverted.isEmpty()) {
      return Refusals.of(
          RefusalCode.INVALID_MEMBERS, "A box's min exceeds its max on an axis.", inverted);
    }
    List<Place> unknown = unknownDimensions(list.protections());
    if (!unknown.isEmpty()) {
      return Refusals.of(
          RefusalCode.UNKNOWN_DIMENSION, "The server has no such dimension.", unknown);
    }

    return transactions.protections.replace(list, transactions::active);
  }

  /// The member `/protections/i/dimension` of each box in a dimension the server does not have, in
  /// the order of the list.
  private List<Place> unknownDimensions(List<Box> boxes) {
    List<String> known =
        game.onServerThread(game::dimensions).stream().map(Info.Dimension::id).toList();
    var places = new ArrayList<Place>();
    for (int i = 0; i < boxes.size(); i++) {
      if (!known.contains(boxes.get(i).dimension())) {
        places.add(new Place.Member("/protections/" + i + "/dimension"));
      }
    }
    return places;
  }
}
