package org.assemblyengine.engine.command;

/// The box of chunks a snapshot request names, as the server's snapshot request takes it. The
/// server checks the ranges and the count, so a box the protocol refuses is refused by the server
/// and not here.
///
/// @param dimension the dimension's resource location
/// @param cx the chunk x of the first chunk
/// @param cz the chunk z of the first chunk
/// @param countX the count of chunks toward positive x
/// @param countZ the count of chunks toward positive z
public record SnapshotBox(String dimension, int cx, int cz, int countX, int countZ) {}
