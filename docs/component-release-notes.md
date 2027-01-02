# Component compatibility release notes

## After Assembly Engine 0.7.0

Components that declare a choice from a socket or use the new word reads require
the first release of `ae` carrying extension API 0.5.41. Set `"api": "0.5.41"` in
`component.json` and rebuild before publishing. Older engines refuse the component
with `AE8006` before loading it. Update Studio before editing these fields.

Components that open a socket or offer an implementation require the first release of
`ae` carrying extension API 0.5.38. Set `"api": "0.5.38"` in `component.json` and rebuild
before publishing. Older engines refuse the component with `AE8006` before loading it.

Libraries that use named `each` rows require the first release of `ae` carrying extension
API 0.5.37. Set `"api": "0.5.37"` in `component.json` and rebuild before publishing.
Older engines refuse the component with `AE8006` before loading it. The new engine also
refuses a library with named rows that declares a lower level, including during repair.

Libraries that use templates require the first release of `ae` carrying extension API
0.5.36. Set `"api": "0.5.36"` in `component.json` before publishing. Older engines
refuse the component with `AE8006`. The new engine also refuses a template library
that declares a lower level. Update `ae` and Studio together before opening a design
with templates.

## Assembly Engine 0.7.0

Update `ae` first. This is the first Engine release that reads
`minimumVersions` and `compatibleSince` in `component.json`. A component can
require a minimum release of a dependency, and a provider can say which
release its consumers must have been built for. The Engine checks the locked
jars before registering any component. When several components need to
move together, use one `ae component add` command with all their IDs or jars
and `--replace`. A refused update leaves the lock and libraries in place.
