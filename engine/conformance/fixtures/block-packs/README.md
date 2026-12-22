# Block-packs fixtures

These conformance fixtures cover block packs. Each case is a site directory and the
outcome of one read of it. Every file here is exact bytes, so `.gitattributes` turns off
line-ending conversion for the directory.

## Layout

A case is a directory that stands for a site directory. It may hold:

- `ae.lock`, the lock;
- `.ae/components/<digest>.jar`, the jar of a component, which need
  not be locked.

And it holds exactly one of these, which is the outcome:

- `findings.txt`: the read's findings, one per line, as the code, the cause, the place's path and
  the named part, separated by single spaces, in the order of `R-COMP-49`;
- `families.txt`: the read gives no finding and these families, one per line, as the block id, the
  id of the component that declares it and the declaration fingerprint, in code point order of
  block ids (an empty file is a read with none).

A conformance test reads each case's directory and compares the outcome with the case's file. For
a case with `findings.txt` it also loads the directory and expects the same findings
(`R-PACK-9`).

## Jars

A jar is a zip file of stored entries, each dated 1980-01-01 00:00: `component.json`,
`fixture/<name>/Entry.class` for the entry class it names, and then the case's block pack data.
`unzip -p <jar> families.json` shows that data. Each class entry is the output of
`javac --release 25 -g:none` for the source below, with `<name>` in its package, compiled against
the classes of `org.assemblyengine.extension.api`, and then its major version, bytes 6 and 7, set
to 65535.

That version is far past any Java release's, so the Java Virtual Machine refuses to define the
class and throws an `UnsupportedClassVersionError`. The class still reads as a class file and
reaches only the allow-list, since those checks read no version. So a
read or load that defined one, even without initializing it, would throw instead of giving the
case's outcome (`R-PACK-8`, `R-PACK-10`). The source also throws when the class is initialized,
constructed or registered. Setting bytes 6 and 7 back to `0x0045` gives the output of `javac`,
which `javap -c` shows, so a jar can be read against the source.

```java
package fixture.<name>;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Registry;

public final class Entry implements Component {
  static {
    if (true) {
      throw new IllegalStateException("loaded");
    }
  }

  public Entry() {
    throw new IllegalStateException("constructed");
  }

  @Override
  public void register(Registry registry) {
    throw new IllegalStateException("registered");
  }
}
```

The test build materializes these jars from the source above and each case's exact descriptor
and data bytes.

## Run the checks

From `engine/`, run `./gradlew :engine:conformance --tests '*BlockPacksConformanceTest'`.
The test reads each case through the component registry. It checks read and load findings
against `findings.txt`, or compares family fingerprints and checks the decoded defaults,
masks, connections and physics. The class entries use major version 65535 to catch a reader
that tries to define a class.

To verify a refusal from the files, follow the lock to each jar. Component findings take
precedence (`R-PACK-7`). For the top-level `families.json`, check the JSON value
(`R-PACK-2`), the schema (`R-PACK-3`), then the family rules cited by the case. In an accepted
case, each `families.txt` fingerprint covers the block ID and declaration (`R-PACK-12`).
Run `./gradlew findingCatalogCheck` to check finding codes and causes against the catalog.

## Cases

| Case | Shows | Requirements |
|---|---|---|
| `declared` | One block pack declares a chest and its declaration fingerprint is checked | `R-PACK-1`, `R-PACK-10`, `R-PACK-11`, `R-PACK-12` |
| `layout-free` | The same declaration with other whitespace, key order and a tab has the same fingerprint, from another pack | `R-PACK-2`, `R-PACK-11`, `R-PACK-12` |
| `nested-file` | A jar whose only data is a broken `data/families.json` is no block pack, beside one that is | `R-PACK-1`, `R-PACK-11` |
| `lock-absent` | A site with no `ae.lock` has no family, even beside a jar whose `families.json` is broken | `R-PACK-1`, `R-PACK-11` |
| `not-a-value-repeated-key` | A declaration with `mask` twice is not a value | `R-PACK-2`, `R-PACK-8`, `R-PACK-9`, `R-PACK-13` |
| `not-a-value-fraction` | A number with a fraction is not a value | `R-PACK-2`, `R-PACK-8`, `R-PACK-9`, `R-PACK-13` |
| `not-a-value-utf8` | A `families.json` with a byte that is not UTF-8 is not a value | `R-PACK-2`, `R-PACK-8`, `R-PACK-9`, `R-PACK-13` |
| `invalid-members-null` | A declaration that is null | `R-PACK-3`, `R-PACK-8`, `R-PACK-9`, `R-PACK-13` |
| `invalid-members-unknown` | A declaration with a member the schema does not know | `R-PACK-3`, `R-PACK-8`, `R-PACK-9`, `R-PACK-13` |
| `invalid-members-no-mask` | A declaration without `mask` | `R-PACK-3`, `R-PACK-8`, `R-PACK-9`, `R-PACK-13` |
| `invalid-members-id-path` | A mask field whose path starts at `id`, which a payload does not hold | `R-PACK-3`, `R-PACK-8`, `R-PACK-9`, `R-PACK-13` |
| `invalid-members-payload` | A `default_payload` that is not base64 | `R-PACK-3`, `R-PACK-8`, `R-PACK-9`, `R-PACK-13` |
| `invalid-members-key` | A key that is no `ResourceId` | `R-PACK-3`, `R-PACK-8`, `R-PACK-9`, `R-PACK-13` |
| `shared-family` | Two packs declare the chest, and each has a finding named by the block | `R-PACK-4`, `R-PACK-8`, `R-PACK-9`, `R-PACK-13` |
| `asymmetric-not-listed-back` | Dirt lists grass, which is declared and does not list dirt back | `R-PACK-5`, `R-PACK-8`, `R-PACK-9`, `R-PACK-13` |
| `asymmetric-undeclared` | Dirt lists mycelium, which no pack declares | `R-PACK-5`, `R-PACK-8`, `R-PACK-9`, `R-PACK-13` |
| `asymmetric-good-and-bad` | Dirt lists grass, which lists it back, and then mycelium, which no pack declares: a finding for dirt, none for grass | `R-PACK-5`, `R-PACK-8`, `R-PACK-9`, `R-PACK-13` |
| `asymmetric-several` | Dirt lists grass, which does not list it back, and mycelium, which no pack declares: one finding for dirt, not one per block | `R-PACK-5`, `R-PACK-8`, `R-PACK-9`, `R-PACK-13` |
| `symmetric-transition` | Dirt and grass, in two packs, each list the other | `R-PACK-5`, `R-PACK-10`, `R-PACK-11`, `R-PACK-12` |
| `first-rule-only` | A pack whose `families.json` breaks `R-PACK-2` and `R-PACK-3` has the first only, its chest is not compared with another pack's, and an asymmetric transition elsewhere gives no finding | `R-PACK-2`, `R-PACK-6`, `R-PACK-8`, `R-PACK-9`, `R-PACK-13` |
| `shared-before-transition` | A shared chest hides an asymmetric transition in a third pack | `R-PACK-4`, `R-PACK-6`, `R-PACK-8`, `R-PACK-9`, `R-PACK-13` |
| `components-first` | A missing jar gives its finding alone, beside a pack whose `families.json` is broken | `R-PACK-7`, `R-PACK-8`, `R-PACK-9` |
| `findings-order` | Findings of both codes from three packs come in the order of `R-COMP-49` | `R-PACK-2`, `R-PACK-4`, `R-PACK-6`, `R-PACK-8`, `R-PACK-9`, `R-PACK-13`, `R-PACK-14` |
| `connections` | An oak fence whose four connection rules each predict a property of its mask, the `families.json` of the plan-directory case `fence-line` | `R-PACK-10`, `R-PACK-11`, `R-PACK-12`, `R-PACK-15` |
| `invalid-members-neighbors` | A connection rule whose `neighbors` is empty | `R-PACK-3`, `R-PACK-8`, `R-PACK-9`, `R-PACK-13` |
| `invalid-members-direction` | A connection rule whose `direction` is `northeast`, which the registry dump does not name | `R-PACK-3`, `R-PACK-8`, `R-PACK-9`, `R-PACK-13` |
| `invalid-members-when` | A neighbor whose `when` holds no property | `R-PACK-3`, `R-PACK-8`, `R-PACK-9`, `R-PACK-13` |
| `invalid-members-repeated-neighbor` | A connection rule that lists the same neighbor twice | `R-PACK-3`, `R-PACK-8`, `R-PACK-9`, `R-PACK-13` |
| `unmasked-connection` | An oak fence whose rules predict `east`, `south` and `west` and whose mask lists `east` and `north`: one finding for the fence, not one per property, and none for a spruce fence whose rule predicts a masked property | `R-PACK-8`, `R-PACK-9`, `R-PACK-13`, `R-PACK-15` |
| `connection-and-transition` | An oak fence whose transition lists a block no pack declares and whose rule predicts a property its mask does not list has a finding of each cause | `R-PACK-5`, `R-PACK-8`, `R-PACK-9`, `R-PACK-13`, `R-PACK-15`, `R-PACK-16` |
| `shared-before-connection` | A shared chest hides an unmasked connection in a third pack | `R-PACK-4`, `R-PACK-8`, `R-PACK-9`, `R-PACK-13`, `R-PACK-16` |
| `physics` | Sand that falls, an oak log, an oak leaf kept when persistent and a birch leaf with no `kept`, the roles the plan cases `sand-over-pit` and `leaf-far-from-log` read | `R-PACK-3`, `R-PACK-10`, `R-PACK-11`, `R-PACK-12` |
| `invalid-members-role` | A `physics` whose `role` is `floats`, which is no role | `R-PACK-3`, `R-PACK-8`, `R-PACK-9`, `R-PACK-13` |
| `invalid-members-kept-role` | A `physics` of the role `falls` with a `kept`, which only a `leaf` has | `R-PACK-3`, `R-PACK-8`, `R-PACK-9`, `R-PACK-13` |
| `invalid-members-kept-empty` | A leaf whose `kept` holds no property | `R-PACK-3`, `R-PACK-8`, `R-PACK-9`, `R-PACK-13` |
| `sturdy` | An oak fence whose four connection rules each list the oak fence and the sturdy face toward the fence, the `families.json` of the plan-directory case `fence-sturdy` | `R-PACK-10`, `R-PACK-11`, `R-PACK-12`, `R-PACK-15`, `R-PACK-70` |
| `invalid-members-sturdy-face` | A sturdy entry whose face is `above`, which the registry dump does not name | `R-PACK-3`, `R-PACK-8`, `R-PACK-9`, `R-PACK-13`, `R-PACK-70` |
| `invalid-members-sturdy-block` | A sturdy entry that also holds `block`, a member besides `sturdy` | `R-PACK-3`, `R-PACK-8`, `R-PACK-9`, `R-PACK-13`, `R-PACK-70` |
| `post` | A cobblestone wall and torch: a wall whose post is `up`, with a rule for each of its four sides, and a block that raises a post | `R-PACK-3`, `R-PACK-10`, `R-PACK-11`, `R-PACK-12`, `R-PACK-110`, `R-PACK-111` |
| `predicted-post` | A cobblestone wall whose rule keyed `up`, of the direction `east`, predicts its post's property, beside a mossy cobblestone wall with a post and four rules that has no finding | `R-PACK-8`, `R-PACK-9`, `R-PACK-13`, `R-PACK-110` |
| `unlined-post` | A cobblestone wall with a post and rules for three sides only, and a mossy cobblestone wall with four rules, two of the direction `east` and none of `north`: a finding for each; a brick wall with a rule for each side has none | `R-PACK-8`, `R-PACK-9`, `R-PACK-13`, `R-PACK-111` |
| `unlined-post-fifth` | A cobblestone wall with a post and a rule for each of the four sides and a fifth, keyed `above`, of the direction `up`: the rules are not exactly four, so it has a finding though every side has its rule | `R-PACK-8`, `R-PACK-9`, `R-PACK-13`, `R-PACK-111` |
| `post-and-connection` | A cobblestone wall whose transition lists a block no pack declares, whose rule keyed `up` predicts its post's property and a property its mask does not list, and none of whose four rules has the direction `west`: a finding of each of the four causes | `R-PACK-5`, `R-PACK-8`, `R-PACK-9`, `R-PACK-13`, `R-PACK-15`, `R-PACK-16`, `R-PACK-110`, `R-PACK-111`, `R-PACK-112` |
| `transition-connection-post-merge` | The same wall declaration adds a repeated, masked merge property: all six transition, connection, post and merge findings survive in `R-COMP-49` order | `R-PACK-5`, `R-PACK-8`, `R-PACK-9`, `R-PACK-13`, `R-PACK-14`, `R-PACK-15`, `R-PACK-16`, `R-PACK-110`, `R-PACK-111`, `R-PACK-112`, `R-PACK-131`, `R-PACK-150` |
| `shared-before-post` | A shared chest hides a wall with rules for three sides only in a third pack | `R-PACK-4`, `R-PACK-8`, `R-PACK-9`, `R-PACK-13`, `R-PACK-112` |
| `invalid-members-post` | A `post` without `lowered` | `R-PACK-3`, `R-PACK-8`, `R-PACK-9`, `R-PACK-13` |
| `invalid-members-raises-post` | A `raises_post` that is false | `R-PACK-3`, `R-PACK-8`, `R-PACK-9`, `R-PACK-13` |
| `merge` | An oak fence whose `merge` lists its four sides and whose mask lists none | `R-PACK-10`, `R-PACK-11`, `R-PACK-12` |
| `empty-merge` | An oak fence whose `merge` is an empty list, which the schema accepts and the family does not: a finding of its own cause, not `invalid_members` | `R-PACK-8`, `R-PACK-9`, `R-PACK-13`, `R-PACK-130` |
| `repeated-merge` | An oak fence whose `merge` names `north` twice: one finding of its own cause, which the schema does not refuse as `invalid_members` | `R-PACK-8`, `R-PACK-9`, `R-PACK-13`, `R-PACK-131` |
| `masked-merge` | An oak fence whose `merge` lists the four sides its mask lists: one finding for the fence, not one per property, and none for a spruce fence whose mask and `merge` name different sides | `R-PACK-8`, `R-PACK-9`, `R-PACK-13`, `R-PACK-150` |
| `partial-masked-merge` | An oak fence whose mask lists `north` and whose `merge` lists `north` and `south`: one of its two merged properties is masked, which is enough for a finding | `R-PACK-8`, `R-PACK-9`, `R-PACK-13`, `R-PACK-150` |
| `repeated-masked-merge` | An oak fence whose mask lists `north` and whose `merge` names `north` twice: a finding of each cause, since neither rule hides the other | `R-PACK-8`, `R-PACK-9`, `R-PACK-13`, `R-PACK-131`, `R-PACK-150` |
| `shared-before-masked-merge` | A shared chest hides a masked `merge` in a third pack | `R-PACK-4`, `R-PACK-6`, `R-PACK-8`, `R-PACK-9`, `R-PACK-13`, `R-PACK-132` |
| `shared-before-merge` | A shared chest hides an empty `merge` in a third pack | `R-PACK-4`, `R-PACK-6`, `R-PACK-8`, `R-PACK-9`, `R-PACK-13`, `R-PACK-132` |
| `covered-wall` | A cobblestone wall with a post whose four side rules each have `covered` `tall` | `R-NEAR-1` |
| `invalid-members-covered-up` | A connection rule for `up` with `covered`, which only a rule for a side has | `R-PACK-3`, `R-PACK-8`, `R-PACK-9`, `R-PACK-13`, `R-NEAR-1` |
| `corner` | An oak stair with a `corner` | `R-PACK-10`, `R-PACK-11`, `R-PACK-12`, `R-NEAR-5` |
| `invalid-members-corner` | A `corner` without `outer_left` | `R-PACK-3`, `R-PACK-8`, `R-PACK-9`, `R-PACK-13`, `R-NEAR-5` |
| `unmasked-corner` | An oak stair whose corner predicts `shape` and whose mask lists `facing` alone | `R-PACK-8`, `R-PACK-9`, `R-PACK-13`, `R-PACK-15`, `R-NEAR-9` |
| `predicted-corner` | A birch stair whose post predicts the corner's property and an oak stair whose connection rule does, beside a spruce stair whose rule predicts another property and that has no finding | `R-PACK-8`, `R-PACK-9`, `R-PACK-13`, `R-NEAR-9` |
