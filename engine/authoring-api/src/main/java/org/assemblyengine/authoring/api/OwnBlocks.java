package org.assemblyengine.authoring.api;

/// The result of asking for all the target's writes in the snapshot dimension.
///
/// @since 0.2.21
public sealed interface OwnBlocks permits OwnBlocksComplete, OwnBlocksUnavailable {}
