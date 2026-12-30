# Independent build comparisons

These are acceptance cases for the [original block query](original.md). Use real plans, receipts,
index merges and recaptures in disposable sites. Start each fresh control from a separate copy of
the same untouched capture, with the same final design, installed versions, settings and inputs.
Give the control its own empty history and no saved answers from the edited site. Compare every
cell of the captured volume, including air, all properties and payloads. Compare the actual
result after applying the plan, including cells outside the new footprint. A second ordinary
solve and plan must settle with zero writes. The old differences below identify the controls.
The required difference after adoption is zero.

## Tunnel moves (ASS-221)

Use the ground generators, tunnel types, fitted grades and acceptance helpers of
`tests/fixture_tunnel_moves.py` and `tests/fixture_tunnels.py` from the ASS-221 trial.
Run every story independently. The changed design must solve and build directly in one plan
without the old cut or fill stop or a detour to a clear line. Compare portal stations, approach
rows, slopes, lining, clear space and the entire world with the fresh control. Retain the checks
for an actual obstruction, protection and a carried road. A solved but unbuilt edit contributes
no receipt and must never replace the history of the last applied plan.

| Starting build | Final design and intervening history | Previous result |
|---|---|---|
| Saddle, bored line from (4, -56, 36) to (123, -56, 36), two fitted grades | Move to Z 38 | Stop |
| Same saddle | Change lamp and rib intervals from 8 and 6 to 12 and 8 on the same line | Stop |
| Same saddle | Extend the far end to X 126 | Stop |
| Sunken ground, covered line from X 22 to 41 at Y -56, Z 20, one fitted grade | Move to Z 28 over the fill | Stop |
| Saddle at Z 36 | Move to Z 38 after an unbuilt design change | 384 cells |
| Saddle at Z 36 | Move to Z 38 after an unbuilt raise | 384 cells |
| Saddle at Z 36 | Move to Z 38 after an accepted solve with no build | 384 cells |
| Bare stone with fitted approaches | Move sideways by two | 238 cells |
| Bare stone with fitted approaches | Lower by one | 1,756 cells |
| Rock, line ending at X 59, Z 24 | Build at Z 33, then return to Z 24 | Equal |
| Same rock | Build at Z 33, accept an unbuilt solve at Z 40, then return to Z 24 | Equal |
| Saddle at Z 38 | Raise to Y -54 | Equal |

Use the saddle's 8 by 7 chunks, with grades over X 0 to 63 and 64 to 127, Y -62 to -12,
Z 0 to 111. For bare stone use the same hill profile with stone through the surface. Keep
the original three unbuilt edits and bare stone inputs from the ASS-221 trials as controls.
Record the precise input of each trial when porting it. Also run the old
Z 36 to 84 to 38 route as a control. At (43, -52, 43) inspect the receipts, current block and
both questions after each build. Confirm that the direct and detour routes agree with fresh.

## Widening a street (ASS-620)

Use the guide valley capture, `hill_street`, `road-climb`, fitted grade and `replant = none`.
Reproduce the control with the street extension at 2c92fa81, the grading extension at
5cdb3329 and the runtime at e5450da1.
Solve, apply, recapture and settle width 13. Before widening, inspect the column X 15, Z 153.
Neither of the upper positions has an accepted road claim.

| Y | Original | Standing | `firstBlocks` | `originalBlocks` |
|---|---|---|---|---|
| 68 | stone | dirt | stone | stone |
| 71 | stone | grass_block | stone | stone |
| 72 | stone | air | absent | stone |

Widen to 15 and settle. The fresh width 15 world has stone at Y 71 and 72. The old widening
keeps grass and air there. The 1,299 standing rows already agree in pin, face mask and clearance.
Compare the claims by position, status and original state. The old 132 differences comprise
128 held claims with different originals, three missing claims and one extra owed claim.
The old settled world differs in 141 cells. Require equality with the fresh formation, claims,
grade and world, including stone at both heights. Check the grade owner and the actual standing
content at each transfer. A foreign replacement or a changed owner must still block an invalid
transfer even when a survey can name the original.

Repeat 13 to 15 to 13 to 15, comparing each step with an independent fresh build. Check the
13 to 11 to 13 control (previously 147 cells), the two-station `std_street` from (22, 71, 153)
to (22, 71, 154) on the valley (30 standing rows, previously eight claims and eight cells),
and the ordinary repeat plan. Withdraw the road and grade, apply and verify the entire original
capture. Rebuild at 15 and compare with fresh again. Preserve legitimate previous claims and
the evidence used to restore them throughout.

For a second small control use the two-station `std_street` from (40, 71, 40) to (40, 71, 41)
with terrain height `70 + max(0, min(4, 37 - x))`. Check the four cells at X 33, Y 71 and 72,
Z 40 and 41. The fresh edge claims stone and dirt. The old widening claims grass and air.
Require the fresh claims and world, then exact restoration on withdrawal.
