package org.assemblyengine.authoring.api;

/// The answer of [Problem#lower(java.util.List)]. A [Lowered] holds the cells and slots a plan
/// would give the forms. A [LoweringRefused] names why a plan would refuse them.
///
/// @since 0.2.4
public sealed interface Lowering permits Lowered, LoweringRefused {}
