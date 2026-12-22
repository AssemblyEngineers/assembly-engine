package org.assemblyengine.engine.plan.core;

/// The `corner` of a block pack family: the property that holds how a stair turns a corner, which
/// the corner rule predicts, the two properties the rule reads and the five values of the first. It
/// is in the shared plan package for the reason [Connection] is.
///
/// @param property the property the corner rule predicts
/// @param facing the property whose value is the side the block faces
/// @param half the property two blocks must agree on to form a corner
/// @param straight the property's value when the block forms no corner
/// @param innerLeft the property's value when the block in back faces left
/// @param innerRight the property's value when the block in back faces right
/// @param outerLeft the property's value when the block in front faces left
/// @param outerRight the property's value when the block in front faces right
public record Corner(
    String property,
    String facing,
    String half,
    String straight,
    String innerLeft,
    String innerRight,
    String outerLeft,
    String outerRight) {}
