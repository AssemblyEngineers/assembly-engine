# Component compatibility release notes

For the first release that includes these fields, replace `{releaseVersion}` here
and in [the extension page](extension-apis.md) with the value of `releaseVersion`
in `engine/gradle.properties` from the shipping checkout. Keep that first release
number on the extension page in later releases.

## Assembly Engine {releaseVersion}

Update `ae` first. This is the first Engine release that reads
`minimumVersions` and `compatibleSince` in `component.json`. A component can
require a minimum release of a dependency, and a provider can say which
release its consumers must have been built for. The Engine checks the locked
jars before registering any component. When several components need to
move together, use one `ae component add` command with all their IDs or jars
and `--replace`. A refused update leaves the lock and libraries in place.
