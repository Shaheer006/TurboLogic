# TurboLogic Bug Log

## Bug #1: Fuel rule fires when fuel is exactly at the reserve limit

| | |
|---|---|
| **Branch** | `bugfix/fuel-reserve-rounding` |
| **Found by** | Comparing the engine with exact decimal arithmetic at the fuel limit |
| **Affected code** | `ExpressionEvaluator` (all number comparisons) |
| **Regression test** | `FuelReserveRoundingTest` |

### Symptom

`FuelSampleReserveInvariant` should fire only when
`fuel.kg < (race.laps_left * fuel.burn_per_lap) + 1.2`. It also fired for some cars whose fuel was
exactly at that limit. The car was then told to lift and coast, and `PUSH_MODE` was vetoed, even
though it had enough fuel.

### Reproduction

Start from the neutral baseline and set:

- `race.laps_left = 1`
- `fuel.burn_per_lap = 2.2`
- `fuel.kg = 3.4`

The limit is 1 * 2.2 + 1.2 = 3.4, so the rule should stay silent, but it fired. Across 0 to 70 laps
and burn rates of 1.0 to 2.5 kg, 202 of the 1,136 exact limits gave the wrong answer.

### Assertion that caught it

We added a runtime assertion to the number comparison: two values that are not equal must differ by
more than rounding error. Running the failing test with `-ea` stopped at the faulty line:

```text
java.lang.AssertionError: 3.4 and 3.4000000000000004 differ only by rounding error
    at com.turbologic.engine.ExpressionEvaluator.compare
```

### Root cause

A `double` cannot store most decimal fractions exactly. In Java, `2.2 + 1.2` gives
`3.4000000000000004`, so `3.4 < 2.2 + 1.2` is true. The evaluator compared these raw values
directly. The rule itself was correct.

### Fix

All number comparisons (`==`, `!=`, `<`, `<=`, `>`, `>=`, `IN`) now go through one `compare` method,
which treats numbers closer than `1e-9` as equal. That is far smaller than any sensor can measure,
so real differences still count: one gram below the limit still fires the rule. The assertion stays
in the code to catch a regression.

### Verification

- `FuelReserveRoundingTest` checks all 1,136 limits, and one gram on each side of each.
- 9 of its 10 tests failed before the fix. All 10 pass after it, along with the rest of the suite.
