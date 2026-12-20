package com.turbologic.ai;

import com.turbologic.shared.AdvisorProposal;
import com.turbologic.shared.StrategyAdvisor;

import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Toggleable, strictly event-triggered middle-hook implementation of {@link StrategyAdvisor}
 * backed by {@link GeminiGateway}, with automatic deterministic local fallback when offline,
 * unconfigured, rate-limited (HTTP 429), or returning malformed output.
 *
 * <p>Can be plugged in or unplugged live at runtime via {@link #setEnabled(boolean)}.
 * Steady-state ticks with an unchanged tactical event signature reuse the car's cached
 * {@link AdvisorProposal} without issuing remote Gemini API calls.
 *
 * <p><b>Safety Boundary:</b> Proposals produced by this class are strictly advisory and never
 * override or bypass TurboDSL {@code SAFETY} vetoes.
 *
 * <p><b>Thread-Safety Argument:</b><br>
 * Uses an {@link AtomicBoolean} for the live {@code enabled} toggle, a {@link ConcurrentHashMap}
 * for per-car event-signature caching, an {@link AtomicLong} diagnostic counter, and the
 * thread-safe {@link GeminiGateway}. Safe for concurrent invocation from multiple
 * {@code CarAgentWorker} threads and Javalin REST handlers.
 */
public final class GeminiStrategyAdvisor implements StrategyAdvisor {

    private static final AdvisorProposal DISABLED_PROPOSAL = new AdvisorProposal(
            false,
            "BYPASSED",
            "Middle StrategyAdvisor disabled; TurboDSL operating directly.",
            "DISABLED",
            0L
    );

    private final GeminiGateway gateway;
    private final AtomicBoolean enabled;
    private final ConcurrentHashMap<String, CachedAdvice> adviceCache = new ConcurrentHashMap<>();
    private final AtomicLong remoteCallCount = new AtomicLong(0L);

    /**
     * Constructs a {@code GeminiStrategyAdvisor} backed by environment configuration,
     * initially disabled ({@code enabled == false}) until toggled on from the Pit-Wall UI.
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> {@code isEnabled() == false} and {@code getRemoteCallCount() == 0}.
     */
    public GeminiStrategyAdvisor() {
        this(new GeminiGateway(), false);
    }

    /**
     * Constructs a {@code GeminiStrategyAdvisor} with an explicit {@link GeminiGateway}
     * and initial toggle state.
     *
     * <p><b>Preconditions:</b> {@code gateway != null}.
     * <p><b>Postconditions:</b> {@code isEnabled() == initiallyEnabled} and {@code getRemoteCallCount() == 0}.
     *
     * @param gateway          lightweight Gemini REST gateway
     * @param initiallyEnabled initial plug-in state of the middle advisor hook
     * @throws NullPointerException if {@code gateway} is null
     */
    public GeminiStrategyAdvisor(GeminiGateway gateway, boolean initiallyEnabled) {
        this.gateway = Objects.requireNonNull(gateway, "gateway must not be null");
        this.enabled = new AtomicBoolean(initiallyEnabled);
    }

    /**
     * Plugs in or unplugs this middle-hook {@code StrategyAdvisor} live at runtime.
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> {@code isEnabled() == newEnabled}; when disabling, cached advice
     * is cleared so re-enabling triggers a fresh event evaluation.
     *
     * @param newEnabled {@code true} to enable tactical advice; {@code false} to bypass cleanly
     */
    public void setEnabled(boolean newEnabled) {
        boolean previous = enabled.getAndSet(newEnabled);
        if (previous && !newEnabled) {
            adviceCache.clear();
        }
    }

    /**
     * Reports whether this middle-hook {@code StrategyAdvisor} is currently plugged in.
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> Returns the live boolean toggle state.
     *
     * @return {@code true} if enabled
     */
    public boolean isEnabled() {
        return enabled.get();
    }

    /**
     * Clears the per-car event-signature cache so the next call re-evaluates fresh tactical advice.
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> All cached per-car proposals are removed.
     */
    public void clearCache() {
        adviceCache.clear();
    }

    /**
     * Returns the total number of remote Gemini HTTP attempts made by this advisor.
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> Return value is {@code >= 0}.
     *
     * @return remote attempt counter
     */
    public long getRemoteCallCount() {
        return remoteCallCount.get();
    }

    /**
     * Produces an advisory tactical strategy proposal for {@code carId}.
     *
     * <p><b>Preconditions:</b>
     * <ul>
     *   <li>{@code carId} is non-null and non-blank.</li>
     *   <li>{@code telemetrySnapshot} is non-null and uses canonical dotted telemetry keys.</li>
     *   <li>{@code radioTag} is non-null.</li>
     * </ul>
     * <p><b>Postconditions:</b>
     * <ul>
     *   <li>If {@code !isEnabled()}, immediately returns a disabled proposal ({@code enabled() == false},
     *       {@code source().equals("DISABLED")}, {@code latencyMs() == 0}) with zero remote calls.</li>
     *   <li>If {@code isEnabled()} and the car's tactical event signature is unchanged since the last
     *       advice, returns the cached proposal with {@code latencyMs() == 0} and makes zero remote calls.</li>
     *   <li>If a new tactical event occurred, attempts Gemini if available and automatically falls back
     *       to deterministic tactical advice ({@code source().equals("FALLBACK")}) on missing key,
     *       offline error, HTTP 429, or malformed response.</li>
     *   <li>Does not mutate {@code telemetrySnapshot}.</li>
     * </ul>
     *
     * @param carId             unique identifier of the car being advised
     * @param telemetrySnapshot flat dotted telemetry snapshot for the car
     * @param radioTag          canonical driver radio tag for the current cycle
     * @return immutable {@link AdvisorProposal}
     * @throws NullPointerException     if {@code carId}, {@code telemetrySnapshot}, or {@code radioTag} is null
     * @throws IllegalArgumentException if {@code carId} is blank
     */
    @Override
    public AdvisorProposal advise(String carId, Map<String, Object> telemetrySnapshot, String radioTag) {
        Objects.requireNonNull(carId, "carId must not be null");
        Objects.requireNonNull(telemetrySnapshot, "telemetrySnapshot must not be null");
        Objects.requireNonNull(radioTag, "radioTag must not be null");
        if (carId.isBlank()) {
            throw new IllegalArgumentException("carId must not be blank");
        }

        if (!enabled.get()) {
            return DISABLED_PROPOSAL;
        }

        String normalizedRadio = radioTag.isBlank() ? "NONE" : radioTag.trim().toUpperCase(Locale.ROOT);
        EventSignature signature = EventSignature.fromTelemetry(telemetrySnapshot, normalizedRadio);

        CachedAdvice cached = adviceCache.get(carId);
        if (cached != null && cached.signature().equals(signature)) {
            AdvisorProposal prior = cached.proposal();
            return new AdvisorProposal(
                    true,
                    prior.recommendedAction(),
                    prior.rationale(),
                    prior.source(),
                    0L
            );
        }

        long startNanos = System.nanoTime();
        AdvisorProposal fresh = null;

        if (gateway.isRemoteAvailable()) {
            remoteCallCount.incrementAndGet();
            String prompt = buildPrompt(carId, telemetrySnapshot, normalizedRadio);
            GeminiResponse response = gateway.generateText(prompt);
            if (response.success()) {
                fresh = parseGeminiAdvice(response.text(), response.latencyMs());
            }
        }

        if (fresh == null) {
            long elapsedMs = Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);
            fresh = buildLocalFallbackAdvice(telemetrySnapshot, normalizedRadio, elapsedMs);
        }

        adviceCache.put(carId, new CachedAdvice(signature, fresh));
        return fresh;
    }

    private static String buildPrompt(String carId, Map<String, Object> t, String radioTag) {
        return "You are an F1 Pit-Wall tactical strategy advisor for " + carId + " at Silverstone.\n"
                + "Your recommendation is advisory only; FIA safety rules still hold veto power.\n"
                + "Telemetry: flag=" + str(t, "track.flag", "GREEN")
                + ", pit_open=" + bool(t, "track.pit_open", true)
                + ", wetness=" + dbl(t, "track.wetness", 0.0)
                + "%, compound=" + str(t, "tire.compound", "MEDIUM")
                + ", wear=" + dbl(t, "tire.wear", 0.0)
                + "%, pressure_psi=" + dbl(t, "tire.pressure_psi", 22.0)
                + ", fuel_kg=" + dbl(t, "fuel.kg", 40.0)
                + ", laps_left=" + integer(t, "race.laps_left", 20)
                + ", ers_pct=" + dbl(t, "ers.battery_pct", 60.0)
                + ", radio_tag=" + radioTag + ".\n"
                + "Reply in EXACTLY two lines:\n"
                + "ACTION: <ONE_SHORT_UPPERCASE_TOKEN>\n"
                + "RATIONALE: <One concise sentence under 18 words>";
    }

    private static AdvisorProposal parseGeminiAdvice(String text, long latencyMs) {
        if (text == null || text.isBlank()) {
            return null;
        }
        String action = null;
        String rationale = null;
        for (String rawLine : text.split("\\R")) {
            String line = rawLine.trim();
            String upper = line.toUpperCase(Locale.ROOT);
            if (upper.startsWith("ACTION:")) {
                String candidate = line.substring("ACTION:".length()).trim()
                        .toUpperCase(Locale.ROOT)
                        .replaceAll("[^A-Z0-9_]", "");
                if (!candidate.isEmpty()) {
                    action = candidate;
                }
            } else if (upper.startsWith("RATIONALE:")) {
                String candidate = line.substring("RATIONALE:".length()).trim();
                if (!candidate.isEmpty()) {
                    rationale = candidate;
                }
            }
        }
        if (action == null || rationale == null) {
            return null;
        }
        return new AdvisorProposal(true, action, rationale, "GEMINI", latencyMs);
    }

    private static AdvisorProposal buildLocalFallbackAdvice(
            Map<String, Object> t, String radioTag, long latencyMs) {
        boolean pitOpen = bool(t, "track.pit_open", true);
        String flag = str(t, "track.flag", "GREEN");
        double wetness = dbl(t, "track.wetness", 0.0);
        double wear = dbl(t, "tire.wear", 0.0);
        double pressure = dbl(t, "tire.pressure_psi", 22.0);
        double fuelKg = dbl(t, "fuel.kg", 40.0);
        double burnPerLap = dbl(t, "fuel.burn_per_lap", 1.6);
        int lapsLeft = integer(t, "race.laps_left", 20);
        double ersPct = dbl(t, "ers.battery_pct", 60.0);
        String compound = str(t, "tire.compound", "MEDIUM");
        boolean isWetCompound = "INTERMEDIATE".equals(compound) || "WET".equals(compound);

        if (("PUNCTURE".equals(radioTag) || "VIBRATION_SEVERE".equals(radioTag)) && pressure <= 17.5) {
            return new AdvisorProposal(
                    true,
                    pitOpen ? "EMERGENCY_PIT" : "SLOW_STAY_OUT",
                    pitOpen ? "Pressure drop fused with driver radio; box immediately for safety."
                            : "Puncture suspected but pit lane closed; limp slowly to pit entry.",
                    "FALLBACK",
                    latencyMs
            );
        }
        if (fuelKg < (lapsLeft * burnPerLap) + 1.2) {
            return new AdvisorProposal(
                    true,
                    "LIFT_AND_COAST",
                    "Projected fuel below 1.2 kg FIA sample reserve; lift and coast 100m.",
                    "FALLBACK",
                    latencyMs
            );
        }
        if ((wetness >= 35.0 || "RAIN_HEAVY".equals(radioTag)) && !isWetCompound) {
            return new AdvisorProposal(
                    true,
                    pitOpen ? "BOX_INTERMEDIATES" : "HOLD_WET_PACE",
                    pitOpen ? "Wet crossover reached on slicks; pit for Intermediates."
                            : "Track wet on slicks while pit lane closed; manage traction carefully.",
                    "FALLBACK",
                    latencyMs
            );
        }
        if (("SC".equals(flag) || "VSC".equals(flag)) && pitOpen && wear >= 45.0 && lapsLeft >= 6) {
            return new AdvisorProposal(
                    true,
                    "SC_CHEAP_STOP",
                    "Neutralized track offers cheap pit-stop window on worn tyres.",
                    "FALLBACK",
                    latencyMs
            );
        }
        if (wear >= 68.0 && pitOpen) {
            return new AdvisorProposal(
                    true,
                    "PROPOSE_UNDERCUT",
                    "Tyre wear approaching cliff; open undercut window onto fresh compound.",
                    "FALLBACK",
                    latencyMs
            );
        }
        if (ersPct <= 22.0 && "GREEN".equals(flag)) {
            return new AdvisorProposal(
                    true,
                    "HARVEST_ERS",
                    "Battery depleted; prioritize super-clipping harvest on main straights.",
                    "FALLBACK",
                    latencyMs
            );
        }
        return new AdvisorProposal(
                true,
                "STAY_OUT",
                "Telemetry balanced across tyre wear, fuel margin, and ERS; extend current stint.",
                "FALLBACK",
                latencyMs
        );
    }

    private static String str(Map<String, Object> t, String key, String defaultValue) {
        Object val = t.get(key);
        return val instanceof String s && !s.isBlank() ? s.trim().toUpperCase(Locale.ROOT) : defaultValue;
    }

    private static boolean bool(Map<String, Object> t, String key, boolean defaultValue) {
        Object val = t.get(key);
        return val instanceof Boolean b ? b : defaultValue;
    }

    private static double dbl(Map<String, Object> t, String key, double defaultValue) {
        Object val = t.get(key);
        if (val instanceof Number n && Double.isFinite(n.doubleValue())) {
            return n.doubleValue();
        }
        return defaultValue;
    }

    private static int integer(Map<String, Object> t, String key, int defaultValue) {
        Object val = t.get(key);
        if (val instanceof Number n && Double.isFinite(n.doubleValue())) {
            return n.intValue();
        }
        return defaultValue;
    }

    private record EventSignature(
            String trackFlag,
            boolean pitOpen,
            boolean wetTrack,
            String compound,
            int wearBucket,
            boolean fuelCritical,
            boolean lateRaceWindow,
            String radioTag
    ) {
        private static EventSignature fromTelemetry(Map<String, Object> t, String radioTag) {
            double fuelKg = dbl(t, "fuel.kg", 40.0);
            double burnPerLap = dbl(t, "fuel.burn_per_lap", 1.6);
            int lapsLeft = integer(t, "race.laps_left", 20);
            double wear = dbl(t, "tire.wear", 0.0);
            return new EventSignature(
                    str(t, "track.flag", "GREEN"),
                    bool(t, "track.pit_open", true),
                    dbl(t, "track.wetness", 0.0) >= 30.0,
                    str(t, "tire.compound", "MEDIUM"),
                    (int) (Math.max(0.0, wear) / 15.0),
                    fuelKg < (lapsLeft * burnPerLap) + 1.2,
                    lapsLeft <= 4,
                    radioTag
            );
        }
    }

    private record CachedAdvice(EventSignature signature, AdvisorProposal proposal) {
    }
}
