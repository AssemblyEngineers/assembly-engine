# Component platform lookup fixtures

Each row of `cases.txt` describes one class lookup. Fields are separated by spaces: launch mode,
the loader that defines the result returned by the platform loader (`none` if it returns no
class), the class's component lookup route, whether the allow-list applies, and the expected
defining loader or `missing`. The API, dependency and own routes describe a class in an API
package, a package exported by a component in the closure, or the component's own jar. The other route
describes an engine or other application class outside those packages and jars. Each row cites
the requirements it verifies.

The `bootstrap` and `platform` results stand for classes such as `java.lang.String` and
`java.sql.Driver`, respectively. The `api` route stands for a class such as
`org.assemblyengine.extension.api.Component`, resolved to the engine's own definition, which the
application loader defines. The `other` route includes
engine classes and `org.assemblyengine.canonical.json` classes outside the API. The `dependency`
route requires the package to be exported by a component in the closure; `own` is a class in
the requesting component's jar. An application-defined result in a row is an input to the model,
not a claim that every runtime and launch mode produces that result for a particular name.

The input explicitly records a platform-initiated result defined by the application loader:
this can arise on a named-module launch. It is not a platform-defined class. A platform-defined
result takes precedence over each other route. These declarative cases are checked independently
of a component loader. They do not run the engine.

A conformance run must map observed class origins and routes to these cases in real classpath and
named-module launches. It must exercise API identity and isolation, and its tests must
detect changes that accept an application-defined platform lookup result. Replaying the model
alone does not establish those behaviors.
