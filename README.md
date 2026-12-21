# TurboLogic

Autonomous 2026 FIA Formula 1 race strategy engine, telemetry validator, and live Pit-Wall dashboard built in Java 21.

## What It Is

Formula 1 pit walls have to balance tyre wear, fuel reserves, hybrid energy deployment, sudden weather changes, and driver radio calls within seconds. TurboLogic models that environment as a live, multi-car autonomous loop at Silverstone: each car runs on its own concurrent worker thread, evaluates incoming telemetry and driver radio against 15 declarative 2026 FIA rules written in **TurboDSL** (an ANTLR4-based domain language), projects multi-lap pit windows recursively, and streams decisions to a live browser dashboard.

Safety rules always run before tactical strategy rules and can veto unsafe calls (such as pitting while the pit lane is closed, pushing on critical fuel, or deploying Boost/Overtake power on a wet track).

## Key Features

- **TurboDSL Rule Engine (ANTLR4):** Parses 15 FIA 2026 `SAFETY` and `STRATEGY` rules (`rules/f1_strategy.turbo`) into an immutable AST with safety-first veto conflict resolution and live hot-reload.
- **Multi-Car Live Simulation:** Adaptive worker pool (2 to 8 concurrent cars, 4 by default) streaming 26-field Silverstone telemetry in real time.
- **Recursive Pit-Window Planner:** Explores multi-lap stay-out and compound-change trajectories across tyre wear cliffs, Pirelli stint caps, fuel reserves, and two-compound rules.
- **Pluggable Gemini AI Layer:** Event-triggered driver radio interpreter and live-toggleable tactical advisor (`gemini-3.5-flash-lite` via Java `HttpClient`), with automatic local deterministic fallback when offline or unconfigured.
- **Two-Tab Pit-Wall Web Interface (Javalin + Three.js + Chart.js):**
  - **Tab 1 — Live Track & Agentic Loop:** 3/4 3D Silverstone circuit with live moving cars, clickable car inspection, live driver radio input, active `SAFETY VETO` alerts, and race-control scenario triggers (Rain, Safety Car, Close Pit, Fuel Critical, Puncture, Car Count).
  - **Tab 2 — Telemetry & Rule Studio:** Live multi-car timing tower, real-time tyre/fuel/ERS charts, recursive pit-window projections, and an interactive TurboDSL editor with live Hot Reload and inline line/column syntax error feedback.

## Quick Start

**Requirements:** Java 21+ and Apache Maven 3.9+.

```bash
# Run the full test suite (264 JUnit 5 tests with assertions enabled)
mvn test

# Compile and launch the live Pit-Wall server
mvn compile exec:java -Dexec.mainClass="com.turbologic.Main"
```

Open **`http://localhost:7070/`** in your browser.

### Optional Environment Variables

| Variable | Default | Purpose |
| :--- | :--- | :--- |
| `TURBOLOGIC_PORT` | `7070` | Local HTTP/WebSocket port for the Pit-Wall UI |
| `TURBOLOGIC_CARS` | `4` | Initial concurrent cars on track (`2`–`8`) |
| `GEMINI_API_KEY` | *(unset)* | Google AI Studio key (uses deterministic fallback if omitted) |
| `GEMINI_MODEL` | `gemini-3.5-flash-lite` | Gemini model ID for radio & strategy hooks |

## Team

- **Shaheer Ahmed Qaiser**
- **Mir Umar Ali Agha**

*SE314 Software Construction — NUST SEECS*
