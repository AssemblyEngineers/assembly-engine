# Tool insertion fixtures

Each case holds one `axes|snap|index|supplied|neighbors|expected` line. Coordinates
are comma-separated integers; a neighbor is `position:min:max`, and `-` means
none. Neighbors describe the state before insertion and do not constrain the
new point. The independent model computes the expected inserted position.
Movement cases hold `snap|coordinate|range|expected`, with `min:max` for a
declared range and `-` for none.

## Cases

| Case | Boundary | Requirements |
|---|---|---|
| `empty` | Empty handle, negative half and off-grid locked axis | `R-TFAIL-5` |
| `append` | Append beside a point with a restrictive range | `R-TFAIL-5` |
| `between` | Insert between points with distinctive ranges and an off-grid locked axis | `R-TFAIL-5` |
| `limit-high` | Upper coordinate limit and off-grid locked axes | `R-TFAIL-5` |
| `limit-low` | Lower coordinate limit and off-grid locked axes | `R-TFAIL-5` |
| `move-high` | Upper coordinate limit after snapping | `R-TFAIL-11` |
| `move-low` | Lower coordinate limit after snapping | `R-TFAIL-11` |
| `move-range-high` | Exact snap above the limit followed by range | `R-TFAIL-11` |
| `move-range-low` | Exact snap below the limit followed by range | `R-TFAIL-11` |
