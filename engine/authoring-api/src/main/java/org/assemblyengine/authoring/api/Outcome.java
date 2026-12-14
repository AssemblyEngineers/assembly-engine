package org.assemblyengine.authoring.api;

/// How a solve ends: with a solved payload and optional store files, or stopped without a solution.
public sealed interface Outcome permits Solution, Stopped {}
