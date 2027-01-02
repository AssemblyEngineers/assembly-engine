# Sockets for tools and solvers

Use the same `Socket<T>` and `Offers<T>` types, ownership rules and word
ordering as for the Engine. Add `socket` and `offer` to `AuthoringRegistry`.
The authoring part exports its own public, non-sealed interface. Its provider
implements that interface in the authoring part. The authoring API needs a
level of 0.2.23. Check it before loading the part and check the declarations
against its claimed level before publishing. Use the component's direct
requirements from the checked descriptor, even if its loader can see more.

Keep the two registration batches separate. Check both before exposing any
authoring offers. Compare only component ID, local name, word and offering
component. Never compare the Java types between sides. A socket opened only
on one side stays local to it. When both sides open it, their word sets and
providers must agree. A missing word names the owner, socket, provider, word
and missing side. If the providers differ, name both with their sides. Report
the mismatch once at the provider's jar and refuse the full authoring load.
Keep the existing order for independent findings. Both empty is valid.

For example, if sample.music opens tone on both sides and sample.voices offers
soft only to the Engine, say “sample.voices offers soft to sample.music's tone
socket in the Engine, but not in its authoring part.” Ask the author to add
the corresponding offer or remove the first one and lock the corrected jar.
Name the component to update or remove. Use AE8022 and refuse the whole
authoring catalog, as for other failures during registration. The first
action that loads the parts reports the finding. This includes `ae solve`,
`ae solve --stale` with work to do, and `ae/job/pending`. Component add
checks the authoring level without executing extension code.

In the extension build, install the jars in a disposable world with a small
assembly and one element for the solver. Run
`ae solve --assembly demo note --component sample.music --solver tune`.
This loads both registrations. Assert that the solve succeeds and exercises
the offer. No extra declarations in the descriptor are needed.

The Engine supplies a value-only summary, including empty sockets. Carry it
with the same checked registration that supplies kind and aspect facts.
Include it in delivery, captures and the worker's generation check. Retain an
explicit distinction between missing facts and an empty set. Rebuild an older
capture if a comparison needs the missing facts. Never infer them from the
closure, load a second copy of the Engine entry to discover them, or consult
the current lock to complete an older capture. A worker receives no Engine
implementation objects. A failed comparison starts no solver or tool.

Test a captured solve and live discovery with separate interfaces and one
provider on both sides. The solver uses the offer, and the Engine part turns
the result into a plan. Cover both directions of missing offers, different
providers, empty and one-sided sockets, direct and indirect requirements,
reversed registration order, early reads, reloads and a restored checkpoint.
Preserve the behavior and plan bytes of components with no sockets. In a
separate test, introduce a mismatch confined to the authoring registration.
Show that the same solved design still plans and that the plan can be applied,
checked and rolled back without loading any authoring part.
