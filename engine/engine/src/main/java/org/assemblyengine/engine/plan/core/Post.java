package org.assemblyengine.engine.plan.core;

/// The `post` of a block pack family: the property that holds a wall's post, which the post rule
/// predicts, and its two values. It is in the shared plan package for the reason [Connection] is.
///
/// @param property the property that holds the post
/// @param raised the property's value when the post is raised
/// @param lowered the property's value when the post is lowered
public record Post(String property, String raised, String lowered) {}
