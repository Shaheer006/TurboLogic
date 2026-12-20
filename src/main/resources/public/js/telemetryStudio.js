/**
 * Tab 2 — Pit-Wall Telemetry & TurboDSL Rule Studio:
 * - Live multi-car Timing Tower (click row to select car)
 * - Live Chart.js telemetry graphs for selected car (Tyre Wear vs. Stint/Cliff, Fuel vs. 1.2kg FIA Reserve, ERS %)
 * - Live TurboDSL Rule Viewer & Editor with Hot Reload (GET /api/rules, POST /api/rules/reload) and inline line/col diagnostics
 * - Operational panels for Recursive Pit-Window projections and recent LLM/Engine decision logs
 */
import { registerStudioModule, selectCar } from './app.js';

const MAX_HISTORY_POINTS = 35;

const studioState = {
    historyByCar: new Map(),
    charts: {
        wear: null,
        fuel: null,
        ers: null
    },
    rulesLoaded: false,
    latestFrame: null,
    selectedCarId: 'CAR-01'
};

const studioRoot = document.getElementById('studio-root');
const refs = {};

function mountStudioLayout() {
    studioRoot.innerHTML = `
        <!-- Top-Left: Live Multi-Car Timing Tower -->
        <section class="studio-panel">
            <div class="panel-header">
                <span class="panel-title">LIVE TIMING TOWER · CLICK ANY CAR TO INSPECT CHARTS</span>
                <span id="studio-active-cars-badge" class="mono-val text-muted">4 CARS</span>
            </div>
            <div class="panel-body">
                <table class="timing-table">
                    <thead>
                        <tr>
                            <th>POS</th>
                            <th>DRIVER</th>
                            <th>LAP</th>
                            <th>TYRE</th>
                            <th>WEAR</th>
                            <th>FUEL</th>
                            <th>ERS</th>
                            <th>MODE / STATUS</th>
                        </tr>
                    </thead>
                    <tbody id="timing-tower-body"></tbody>
                </table>
            </div>
        </section>

        <!-- Top-Right: Live TurboDSL Rule Studio with Hot Reload -->
        <section class="studio-panel" style="grid-row: span 2;">
            <div class="panel-header">
                <span class="panel-title">TURBODSL RULE STUDIO · EDIT &amp; HOT-RELOAD FIA RULES LIVE</span>
                <div style="display:flex;align-items:center;gap:8px;">
                    <span id="rule-count-label" class="mono-val text-muted">15 RULES</span>
                    <button id="btn-rules-refresh" class="ctrl-btn" type="button">RESET</button>
                    <button id="btn-rules-reload" class="btn-primary" type="button">HOT RELOAD</button>
                </div>
            </div>
            <div class="panel-body" style="display:flex;flex-direction:column;">
                <textarea id="rule-editor-textarea" class="rule-editor" spellcheck="false" aria-label="TurboDSL Rule Source Editor"></textarea>
                <div id="rule-reload-feedback" class="rule-feedback ok">
                    Active ruleset loaded. Edit rules above and click HOT RELOAD to validate &amp; swap live.
                </div>
            </div>
        </section>

        <!-- Bottom-Left: Charts + Operational Pit Window & Decision Logs -->
        <section class="studio-panel">
            <div class="panel-header">
                <span class="panel-title">SELECTED CAR TELEMETRY CHARTS &amp; PROJECTIONS</span>
                <span id="studio-selected-label" class="mono-val">CAR-01 · VER</span>
            </div>
            <div class="panel-body" style="display:flex;flex-direction:column;gap:12px;">
                <div class="charts-stack">
                    <div class="chart-box">
                        <div class="chart-box-title">TYRE WEAR (%) VS. 80% CLIFF</div>
                        <div class="chart-canvas-wrap"><canvas id="chart-wear"></canvas></div>
                    </div>
                    <div class="chart-box">
                        <div class="chart-box-title">FUEL KG VS. 1.2 KG FIA RESERVE</div>
                        <div class="chart-canvas-wrap"><canvas id="chart-fuel"></canvas></div>
                    </div>
                    <div class="chart-box">
                        <div class="chart-box-title">ERS BATTERY (%) · HARVEST / OVERTAKE</div>
                        <div class="chart-canvas-wrap"><canvas id="chart-ers"></canvas></div>
                    </div>
                </div>

                <div class="ops-split">
                    <div>
                        <div class="chart-box-title" style="margin-bottom:6px;">RECURSIVE PIT-WINDOW PROJECTION</div>
                        <div id="pit-plan-summary" class="pit-plan-summary">Awaiting telemetry projection...</div>
                        <ul id="pit-stop-list" class="pit-stop-list"></ul>
                    </div>
                    <div>
                        <div class="chart-box-title" style="margin-bottom:6px;">RECENT LLM &amp; ENGINE DECISION LOGS</div>
                        <ul id="decision-log-list" class="event-log-list"></ul>
                    </div>
                </div>

                <div>
                    <div class="chart-box-title" style="margin-bottom:6px;">LIVE 26-FIELD CANONICAL TELEMETRY MATRIX (SELECTED CAR)</div>
                    <div id="studio-26-matrix" class="studio-26-matrix"></div>
                </div>
            </div>
        </section>
    `;

    refs.activeCarsBadge = document.getElementById('studio-active-cars-badge');
    refs.timingBody = document.getElementById('timing-tower-body');
    refs.selectedLabel = document.getElementById('studio-selected-label');
    refs.ruleCountLabel = document.getElementById('rule-count-label');
    refs.ruleEditor = document.getElementById('rule-editor-textarea');
    refs.ruleFeedback = document.getElementById('rule-reload-feedback');
    refs.btnRulesReload = document.getElementById('btn-rules-reload');
    refs.btnRulesRefresh = document.getElementById('btn-rules-refresh');
    refs.pitPlanSummary = document.getElementById('pit-plan-summary');
    refs.pitStopList = document.getElementById('pit-stop-list');
    refs.decisionLogList = document.getElementById('decision-log-list');
    refs.studio26Matrix = document.getElementById('studio-26-matrix');

    refs.btnRulesReload.addEventListener('click', handleHotReload);
    refs.btnRulesRefresh.addEventListener('click', () => loadRulesFromServer(true));

    initCharts();
    loadRulesFromServer(false);
}

function initCharts() {
    if (typeof window.Chart === 'undefined') {
        return;
    }
    const baseOptions = (minY, maxY) => ({
        responsive: true,
        maintainAspectRatio: false,
        animation: false,
        plugins: {
            legend: {
                display: true,
                labels: {
                    color: '#98a4b7',
                    boxWidth: 10,
                    font: { family: 'JetBrains Mono, monospace', size: 9 }
                }
            }
        },
        scales: {
            x: { display: false },
            y: {
                min: minY,
                max: maxY,
                ticks: {
                    color: '#667387',
                    font: { family: 'JetBrains Mono, monospace', size: 9 },
                    maxTicksLimit: 5
                },
                grid: { color: '#1a2230' }
            }
        }
    });

    studioState.charts.wear = new window.Chart(document.getElementById('chart-wear'), {
        type: 'line',
        data: {
            labels: [],
            datasets: [
                { label: 'Wear %', data: [], borderColor: '#f5c518', borderWidth: 1.8, pointRadius: 0, tension: 0.2 },
                { label: '80% Cliff', data: [], borderColor: '#e10600', borderWidth: 1, borderDash: [4, 3], pointRadius: 0 }
            ]
        },
        options: baseOptions(0, 100)
    });

    studioState.charts.fuel = new window.Chart(document.getElementById('chart-fuel'), {
        type: 'line',
        data: {
            labels: [],
            datasets: [
                { label: 'Fuel kg', data: [], borderColor: '#edf1f7', borderWidth: 1.8, pointRadius: 0, tension: 0.2 },
                { label: '1.2kg Req', data: [], borderColor: '#e10600', borderWidth: 1, borderDash: [4, 3], pointRadius: 0 }
            ]
        },
        options: baseOptions(0, undefined)
    });

    studioState.charts.ers = new window.Chart(document.getElementById('chart-ers'), {
        type: 'line',
        data: {
            labels: [],
            datasets: [
                { label: 'ERS %', data: [], borderColor: '#2ea043', borderWidth: 1.8, pointRadius: 0, tension: 0.2 },
                { label: '22% Harvest', data: [], borderColor: '#2f81f7', borderWidth: 1, borderDash: [4, 3], pointRadius: 0 }
            ]
        },
        options: baseOptions(0, 100)
    });
}

async function loadRulesFromServer(forceOverwrite) {
    try {
        const res = await fetch('/api/rules');
        if (!res.ok) return;
        const data = await res.json();
        refs.ruleCountLabel.textContent = `${data.loadedRuleCount} RULES`;
        if (!studioState.rulesLoaded || forceOverwrite) {
            refs.ruleEditor.value = data.sourceText || '';
            studioState.rulesLoaded = true;
            setRuleFeedback(true, `Loaded ${data.loadedRuleCount} active TurboDSL rules from engine.`);
        }
    } catch (_) {
        // Retry on activation if backend wasn't ready
    }
}

async function handleHotReload() {
    const sourceText = refs.ruleEditor.value;
    refs.btnRulesReload.disabled = true;
    try {
        const res = await fetch('/api/rules/reload', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ sourceText })
        });
        const result = await res.json();
        if (result.success) {
            refs.ruleCountLabel.textContent = `${result.loadedRuleCount} RULES`;
            setRuleFeedback(true, `Hot-reloaded ${result.loadedRuleCount} rules live with zero race interruption.`);
        } else {
            const errors = (result.errors || [])
                .map((e) => `Line ${e.line}, Col ${e.column}: ${e.message}`)
                .join('\n');
            setRuleFeedback(
                false,
                `Reload rejected (${result.loadedRuleCount} prior rules kept active):\n${errors || 'Syntax error'}`
            );
        }
    } catch (err) {
        setRuleFeedback(false, `Hot-reload request failed: ${err.message}`);
    } finally {
        refs.btnRulesReload.disabled = false;
    }
}

function setRuleFeedback(ok, message) {
    refs.ruleFeedback.className = `rule-feedback ${ok ? 'ok' : 'err'}`;
    refs.ruleFeedback.textContent = message;
}

function recordCarTelemetryHistory(cars) {
    const activeIds = new Set(cars.map((c) => c.carId));
    for (const id of studioState.historyByCar.keys()) {
        if (!activeIds.has(id)) {
            studioState.historyByCar.delete(id);
        }
    }

    cars.forEach((car) => {
        const t = car.telemetry || {};
        let hist = studioState.historyByCar.get(car.carId);
        if (!hist) {
            hist = { labels: [], wear: [], cliff: [], fuel: [], fuelReq: [], ers: [], ersLow: [] };
            studioState.historyByCar.set(car.carId, hist);
        }
        const lapsLeft = Number(t['race.laps_left'] || 0);
        const burn = Number(t['fuel.burn_per_lap'] || 1.6);
        const reqFuel = Number(((lapsLeft * burn) + 1.2).toFixed(1));

        hist.labels.push(`L${car.lap}`);
        hist.wear.push(Number(t['tire.wear'] || 0));
        hist.cliff.push(80);
        hist.fuel.push(Number(t['fuel.kg'] || 0));
        hist.fuelReq.push(reqFuel);
        hist.ers.push(Number(t['ers.battery_pct'] || 0));
        hist.ersLow.push(22);

        if (hist.labels.length > MAX_HISTORY_POINTS) {
            Object.values(hist).forEach((arr) => arr.shift());
        }
    });
}

function renderTimingTower(cars, selectedCarId) {
    const sorted = [...cars].sort((a, b) => (b.lap + b.trackProgress) - (a.lap + a.trackProgress));
    refs.activeCarsBadge.textContent = `${sorted.length} CARS`;
    refs.timingBody.innerHTML = '';

    sorted.forEach((car, idx) => {
        const t = car.telemetry || {};
        const compound = String(t['tire.compound'] || 'MEDIUM');
        const wear = Number(t['tire.wear'] || 0);
        const fuel = Number(t['fuel.kg'] || 0);
        const ers = Number(t['ers.battery_pct'] || 0);
        const mode = deriveCarMode(car);

        const tr = document.createElement('tr');
        if (car.carId === selectedCarId) {
            tr.className = 'selected-row';
        }
        tr.innerHTML = `
            <td>P${idx + 1}</td>
            <td><strong>${escapeHtml(car.driverCode)}</strong> <span class="text-muted">${escapeHtml(car.carId)}</span></td>
            <td>${car.lap}</td>
            <td><span class="compound-dot compound-${compound.toLowerCase()}" style="margin-right:5px;vertical-align:middle;"></span>${escapeHtml(compound.slice(0, 3))}</td>
            <td class="${wear >= 75 ? 'text-danger' : wear >= 55 ? 'text-warn' : ''}">${wear.toFixed(1)}%</td>
            <td>${fuel.toFixed(1)} kg</td>
            <td>${Math.round(ers)}%</td>
            <td class="${mode.cssClass}">${escapeHtml(mode.label)}</td>
        `;
        tr.addEventListener('pointerdown', (e) => {
            e.preventDefault();
            selectCar(car.carId);
        });
        refs.timingBody.appendChild(tr);
    });
}

function deriveCarMode(car) {
    const report = car.latestReport || {};
    if (report.activeVetoes && report.activeVetoes.length > 0) {
        return { label: `VETO:${report.activeVetoes[0]}`, cssClass: 'text-danger' };
    }
    if (car.inPit) {
        return { label: 'IN PIT LANE', cssClass: 'text-warn' };
    }
    const executed = report.executedActions || [];
    const modeAction = executed.find((a) => a.actionType === 'SET_MODE' || a.actionType === 'ENFORCE');
    if (modeAction && modeAction.arguments?.length) {
        return { label: modeAction.arguments[0], cssClass: 'text-ok' };
    }
    return { label: 'BALANCED', cssClass: 'text-muted' };
}

function updateSelectedCharts(car) {
    refs.selectedLabel.textContent = `${car.carId} · ${car.driverCode}`;
    const hist = studioState.historyByCar.get(car.carId);
    if (!hist || !studioState.charts.wear) return;

    studioState.charts.wear.data.labels = hist.labels;
    studioState.charts.wear.data.datasets[0].data = hist.wear;
    studioState.charts.wear.data.datasets[1].data = hist.cliff;
    studioState.charts.wear.update('none');

    studioState.charts.fuel.data.labels = hist.labels;
    studioState.charts.fuel.data.datasets[0].data = hist.fuel;
    studioState.charts.fuel.data.datasets[1].data = hist.fuelReq;
    studioState.charts.fuel.update('none');

    studioState.charts.ers.data.labels = hist.labels;
    studioState.charts.ers.data.datasets[0].data = hist.ers;
    studioState.charts.ers.data.datasets[1].data = hist.ersLow;
    studioState.charts.ers.update('none');
}

function renderRecursivePlan(car) {
    const plan = car.recursivePlan;
    if (!plan) {
        refs.pitPlanSummary.textContent = 'No recursive projection available.';
        refs.pitStopList.innerHTML = '';
        return;
    }

    refs.pitPlanSummary.textContent =
        `${plan.summary} | Horizon: ${plan.horizonLapsEvaluated}L · States: ${plan.statesExplored} · 2-Compound: ${plan.twoCompoundCompliant ? 'OK' : 'PENDING'}`;

    refs.pitStopList.innerHTML = '';
    const stops = plan.plannedStops || [];
    if (stops.length === 0) {
        const li = document.createElement('li');
        li.className = 'pit-stop-item';
        li.innerHTML = '<span>NO STOP SCHEDULED IN HORIZON</span><span class="text-ok">STAY OUT</span>';
        refs.pitStopList.appendChild(li);
        return;
    }

    stops.forEach((stop) => {
        const li = document.createElement('li');
        li.className = 'pit-stop-item';
        li.innerHTML = `
            <span>LAP ${stop.lapNumber} → <strong>${escapeHtml(stop.targetCompound)}</strong> (${escapeHtml(stop.reason)})</span>
            <span class="text-muted">WEAR ${Number(stop.projectedWearAtPit).toFixed(0)}%</span>
        `;
        refs.pitStopList.appendChild(li);
    });
}

function renderDecisionLogs(events) {
    refs.decisionLogList.innerHTML = '';
    const recent = [...(events || [])].slice(-8).reverse();
    if (recent.length === 0) {
        const li = document.createElement('li');
        li.className = 'event-log-item text-muted';
        li.textContent = 'No race-control events recorded yet.';
        refs.decisionLogList.appendChild(li);
        return;
    }

    recent.forEach((ev) => {
        const li = document.createElement('li');
        let catClass = '';
        if (ev.category === 'SAFETY_VETO') catClass = 'event-cat-veto';
        else if (ev.category === 'PIT_CALL') catClass = 'event-cat-pit';
        else if (ev.category === 'RADIO') catClass = 'event-cat-radio';

        li.className = `event-log-item ${catClass}`;
        li.innerHTML = `
            <span><strong>[${escapeHtml(ev.carId)}]</strong> ${escapeHtml(ev.message)}</span>
            <span class="text-muted">#${ev.sequenceNumber}</span>
        `;
        refs.decisionLogList.appendChild(li);
    });
}

function renderStudio26Matrix(car) {
    if (!refs.studio26Matrix) return;
    const t = car.telemetry || {};
    const keys = Object.keys(t).sort();
    refs.studio26Matrix.innerHTML = keys.map((key) => {
        const raw = t[key];
        const val = typeof raw === 'number' && !Number.isInteger(raw) ? raw.toFixed(2) : String(raw);
        return `<div class="t26-row"><span class="t26-key">${escapeHtml(key)}</span><span class="t26-val">${escapeHtml(val)}</span></div>`;
    }).join('');
}

function escapeHtml(text) {
    return String(text)
        .replace(/&/g, '&amp;')
        .replace(/</g, '&lt;')
        .replace(/>/g, '&gt;')
        .replace(/"/g, '&quot;');
}

mountStudioLayout();

registerStudioModule({
    updateFrame(frame, selectedCarId) {
        studioState.latestFrame = frame;
        studioState.selectedCarId = selectedCarId;
        const cars = frame.cars || [];
        recordCarTelemetryHistory(cars);
        renderTimingTower(cars, selectedCarId);

        const selectedCar = cars.find((c) => c.carId === selectedCarId);
        if (selectedCar) {
            updateSelectedCharts(selectedCar);
            renderRecursivePlan(selectedCar);
            renderStudio26Matrix(selectedCar);
        }
        renderDecisionLogs(frame.recentEvents || []);
    },
    onActivated(frame, selectedCarId) {
        if (!studioState.rulesLoaded) {
            loadRulesFromServer(false);
        }
        if (frame) {
            this.updateFrame(frame, selectedCarId);
        }
        Object.values(studioState.charts).forEach((c) => c?.resize());
    }
});
