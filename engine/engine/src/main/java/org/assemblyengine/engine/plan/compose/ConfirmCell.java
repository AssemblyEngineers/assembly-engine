package org.assemblyengine.engine.plan.compose;

import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Content;

/// A cell the plan adopts in place: apply checks that the world still holds it and does not write
/// it.
///
/// @param at the cell
/// @param from the content the stored snapshot gives the cell, which is what the element sets
/// @param owner the element that adopts the cell and the role it owns it under
public record ConfirmCell(Position at, Content from, Owner owner) implements PlanCell {}
