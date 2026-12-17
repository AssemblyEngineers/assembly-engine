package org.assemblyengine.engine.command;

/// An inspection record written at a path relative to the site for a plan.
public record Noted(String path, String planId) {}
