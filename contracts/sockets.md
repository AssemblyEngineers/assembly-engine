# Sockets for the Engine

A component opens a named socket for implementations of an interface it exports.
Another component can offer an implementation under a word. The Engine handles
names, types and ownership. The opener decides what a word does.

## Registration

Use `Socket<T>(String component, Name name, Class<T> type)` in the extension API.
The component ID and local name identify the socket. Use the existing descriptor
and `Name` rules. The type is a public, non-sealed interface defined by the opening
component in one of its exported packages. The Engine calls providers through a
proxy of that interface. The class literal identifies the interface across
loaders. No new reflection or class loader access is available to components.

The opener exports the declaration with its interface:

```java
public interface Tone {
  Socket<Tone> SOCKET = new Socket<>("sample.music", new Name("tone"), Tone.class);
  long pitch();
}
```

In the opening component's `register`:

```java
Offers<Tone> tones = registry.socket(Tone.SOCKET);
registry.offer(Tone.SOCKET, new Name("clear"), new ClearTone());
```

In a component listing `sample.music` directly in `requires`:

```java
registry.offer(Tone.SOCKET, new Name("soft"), new SoftTone());
```

Only the owner can open the socket. It can offer to itself. Another component
needs a direct requirement on the owner. Seeing an exported package through
another component is insufficient. The Engine takes the registering identity
from the registry, never from an offer. Check the actual interface and instance
at runtime even for raw or unchecked Java calls. Two declarations with the same
identity and different types conflict. Two scopes can use the same local name.

## Handover

The opener retains the returned `Offers<T>` in its registered work. Its
`List<Name> words()` and `Optional<T> find(Name word)` become readable only
after all components have registered and the entire load has passed validation.
Early access fails with a registration finding. No partial list, provisional
winner or fallback depends on load order. A socket can be empty. Its words are
immutable and ordered by code point. An absent word gives an empty optional.

The view belongs to that load alone. A different lock or reload gets a new view.
Keep offers and their implementations out of static state, serialized data and
the public registry metadata. Retain the offering component's identity and
locked version beside each entry for later dependency checks. Invoke an offer
only through the declared interface, under the existing component invocation
rules. Attribute an unchecked provider exception to the provider, socket and word,
and retain the original cause. Pass through checked exceptions declared by the
interface. Preserve the existing guards on Engine objects crossing the boundary.

## Refusals

Use the registry's existing finding family, with distinct causes and advice.
Validate the whole batch before publishing any registrations. Report conflicts
in stable identity and word order, including all parties in component ID order.

| Problem | Message example | Next step |
| --- | --- | --- |
| Wrong opener | Only sample.music can open its tone socket. | Open it in sample.music. |
| Missing direct requirement | sample.voices offers to sample.music's tone socket but does not require sample.music. | Add sample.music to requires or remove this offer. |
| Unopened socket | sample.voices offers soft, but sample.music opens no socket named tone. | Check the socket name and the installed version of sample.music. |
| Duplicate opening | sample.music opens tone twice. | Keep one declaration. |
| Wrong interface | sample.voices offers soft with a different interface from sample.music's tone socket. | Use the interface exported by sample.music. |
| Duplicate word | sample.first and sample.second both offer soft to sample.music's tone socket. | Give the offers different words or remove one. |
| Early access | sample.music reads tone before registration is complete. | Read the offers when lowering an element. |

Apply the duplicate rule within a single component too. Name it once and say
it offers the word twice. Reject an interface that the owner does not export
or a value that does not implement it, naming the offending component and
expected type. Follow the existing registration rules for null arguments and
calls after registration returns.

## Boundaries and proof

This first change covers the Engine part that lowers solved elements. The solver
will register separately under the same owner and name, with its own interface.
A socket opened on only one side is local to that
side. If both open it, every word must have the same provider on both sides.
Name the provider and missing side in a refusal. Compare identities and words,
never Java classes across the two parts.

Later, a choice in an element or settings group can use the available words.
A fixed default must be offered in the selected lock.
Never pick a default implicitly. Show the offering component beside every word
in completions and in the choice field. If a saved design uses a word that is
no longer offered, put the finding at that word. Name its former provider when
the lock identifies it. Otherwise name the missing word and socket without
guessing a provider. List the remaining words with their providers, or say
that no words are available. Use the same lookup for settings and members.
Record only the offers an element uses
with their provider versions when implementing staleness. Existing fixed choices
and plans retain their behavior in this first change.

These declarations require extension API 0.5.38. An
older Engine refuses that level with AE8006 before loading code. Components
using only previous APIs keep their behavior. A registry missing socket support
must refuse registration explicitly.

Use real fixture jars with one opener and two providers. Check identical plan
bytes and word order in both registration orders, including offers recorded
before the opener. Cover every refusal, a transitive requirement, unrelated
owners with a shared spelling, an empty socket, and a second load with a
provider removed. Prove that applying, checking and rolling back a plan load
no extension code, including the offered implementations.
