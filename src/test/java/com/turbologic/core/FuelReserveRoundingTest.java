package com.turbologic.core;

import com.turbologic.engine.TurboDSLEngine;
import com.turbologic.model.RaceStateContext;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/*
 * Regression tests for Bug #1 (see docs/BUG_LOG.md): floating-point rounding made
 * FuelSampleReserveInvariant fire when the fuel was exactly at its limit.
 *
 * Equivalence Partitions:
 *   - fuel below, exactly at, and above laps_left * burn_per_lap + 1.2
 *   - comparisons of values that differ only by rounding: ==, !=, <, <=, >, >=, IN
 * Boundary Values:
 *   - the exact decimal limit for 0 to 70 laps and burn rates of 1.0 to 2.5 kg
 *   - one gram (0.001 kg) on each side of the limit
 * Rep-Exposure Attacks:
 *   - covered in RepExposureTest
 */
class FuelReserveRoundingTest {

    private static final String RULE = "FuelSampleReserveInvariant";
    private static final BigDecimal GRAM = new BigDecimal("0.001");
    private static final RaceStateContext BASELINE =
            RaceStateContext.fromMap(TelemetryFixtures.baseline());

    private static TurboDSLEngine engine;

    @BeforeAll
    static void loadCanonicalRules() throws IOException {
        engine = TurboDSLEngine.fromFile(Path.of("rules", "f1_strategy.turbo"));
    }

    private static boolean fires(int lapsLeft, BigDecimal burn, BigDecimal fuel) {
        RaceStateContext state = BASELINE.withOverrides(
                Map.of("race.laps_left", lapsLeft, "fuel.burn_per_lap", burn, "fuel.kg", fuel));
        return engine.evaluate(state.asMap()).triggeredSafetyRules().contains(RULE);
    }

    @Test
    void oneLapAtTheExactLimitIsSafe() {
        // 1 * 2.2 + 1.2 is 3.4, but in double arithmetic it is 3.4000000000000004.
        assertFalse(fires(1, new BigDecimal("2.2"), new BigDecimal("3.4")));
    }

    @Test
    void theLimitIsExactForEveryRaceDistance() {
        List<String> wrong = new ArrayList<>();
        for (int laps = 0; laps <= 70; laps++) {
            for (int tenths = 10; tenths <= 25; tenths++) {
                BigDecimal burn = BigDecimal.valueOf(tenths, 1);
                // BigDecimal gives the true decimal limit, free of rounding error.
                BigDecimal limit = burn.multiply(BigDecimal.valueOf(laps)).add(new BigDecimal("1.2"));
                if (fires(laps, burn, limit) || fires(laps, burn, limit.add(GRAM))
                        || !fires(laps, burn, limit.subtract(GRAM))) {
                    wrong.add(laps + " laps at " + burn + " kg");
                }
            }
        }
        assertEquals(List.of(), wrong);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "0.1 + 0.2 == 0.3",
            "NOT 0.1 + 0.2 != 0.3",
            "0.1 + 0.2 <= 0.3",
            "NOT 0.1 + 0.2 > 0.3",
            "0.3 >= 0.1 + 0.2",
            "NOT 0.3 < 0.1 + 0.2",
            "0.1 + 0.2 IN [0.3]",
            "0.3 < 0.301 AND 0.3 != 0.301"
    })
    void everyComparisonIgnoresRoundingError(String condition) {
        TurboDSLEngine custom = new TurboDSLEngine(
                "RULE \"R\" TYPE STRATEGY PRIORITY 1: WHEN " + condition + " THEN RADIO(\"x\")");

        assertTrue(custom.evaluate(BASELINE.asMap()).triggeredStrategyRules().contains("R"));
    }
}
