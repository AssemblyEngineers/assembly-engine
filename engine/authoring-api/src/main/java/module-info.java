/// The API an authoring part is written against: the tools a user drags and the solvers that work
/// out geometry, which the worker loads and calls. It gives a part the extension API's types too,
/// so a part reads an element as a lowerer does.
module org.assemblyengine.authoring.api {
  requires transitive org.assemblyengine.extension.api;

  exports org.assemblyengine.authoring.api;
  exports org.assemblyengine.authoring.kernel to
      org.assemblyengine.authoring;
}
