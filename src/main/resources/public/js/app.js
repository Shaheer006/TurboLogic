/**
 * TurboLogic Pit-Wall Controller:
 * Connects to WS /ws/telemetry (with automatic SSE /api/stream fallback),
 * drives Tab 1 (Silverstone 3D circuit + 4-stage Perceive->Reason->Verify->Act pipeline),
 * and exposes clean frame/selection hooks for Tab 2 (Telemetry & Rule Studio).
 */
import { SilverstoneTrackView } from './silverstone3d.js';

const state = {
    selectedCarId: 'CAR-01',
    latestFrame: null,
    activeTab: 'live',
    trackView: null,
    studioModule: null,
    ws: null,
    sse: null
};

const el = {
    tabButtons: document.querySelectorAll('.tab-btn'),
    tabLive: document.getElementById('tab-live'),
    tabStudio: document.getElementById('tab-studio'),

    hdrFlag: document.getElementById('hdr-flag'),
    hdrPit: document.getElementById('hdr-pit'),
    hdrWetness: document.getElementById('hdr-wetness'),
    hdrStream: document.getElementById('hdr-stream'),

    canvasHost: document.getElementById('silverstone-canvas-host'),
    carSelectorBar: document.getElementById('car-selector-bar'),
    hudWorkerCount: document.getElementById('hud-worker-count'),
    btnCamIso: document.getElementById('btn-cam-iso'),
    btnCamTop: document.getElementById('btn-cam-top'),

    selCompoundDot: document.getElementById('sel-compound-dot'),
    selCarId: document.getElementById('sel-car-id'),
    selDriverCode: document.getElementById('sel-driver-code'),
    selLap: document.getElementById('sel-lap'),
    selTrackState: document.getElementById('sel-track-state'),
    agentNarrative: document.getElementById('agent-narrative'),
    ctrlCarTargetLbl: document.getElementById('ctrl-car-target-lbl'),

    pWear: document.getElementById('p-wear'),
    pFuel: document.getElementById('p-fuel'),
    pErs: document.getElementById('p-ers'),
    pPressure: document.getElementById('p-pressure'),
    pGap: document.getElementById('p-gap'),
    pCompound: document.getElementById('p-compound'),

    radioForm: document.getElementById('radio-form'),
    radioInput: document.getElementById('radio-input'),

    advisorToggle: document.getElementById('advisor-toggle'),
    rRadioTag: document.getElementById('r-radio-tag'),
    rRadioSrc: document.getElementById('r-radio-src'),
    rAdvisorAction: document.getElementById('r-advisor-action'),
    rAdvisorSrc: document.getElementById('r-advisor-src'),
    rAdvisorRationale: document.getElementById('r-advisor-rationale'),

    vetoAlertBox: document.getElementById('veto-alert-box'),
    vetoBannerBody: document.getElementById('veto-banner-body'),
    vSafetyRules: document.getElementById('v-safety-rules'),
    vStrategyRules: document.getElementById('v-strategy-rules'),

    actCommands: document.getElementById('act-commands'),
    actRadio: document.getElementById('act-radio'),

    ctrlRain: document.getElementById('ctrl-rain'),
    ctrlSc: document.getElementById('ctrl-sc'),
    ctrlPit: document.getElementById('ctrl-pit'),
    ctrlFuel: document.getElementById('ctrl-fuel'),
    ctrlPuncture: document.getElementById('ctrl-puncture'),
    ctrlPlayPause: document.getElementById('ctrl-playpause'),
    ctrlCarCount: document.getElementById('ctrl-car-count')
};

function init() {
    setupTabs();
    setupTrackView();
    setupControls();
    fetchInitialState();
    connectWebSocket();
}

function setupTabs() {
    el.tabButtons.forEach((btn) => {
        btn.addEventListener('click', () => {
            const target = btn.dataset.tab;
            state.activeTab = target;
            el.tabButtons.forEach((b) => {
                const isActive = b.dataset.tab === target;
                b.classList.toggle('active', isActive);
                b.setAttribute('aria-selected', String(isActive));
            });
            el.tabLive.classList.toggle('active', target === 'live');
            el.tabStudio.classList.toggle('active', target === 'studio');
            if (target === 'live') {
                setTimeout(() => state.trackView?.resize(), 20);
            }
            if (target === 'studio' && state.studioModule && state.studioModule.onActivated) {
                state.studioModule.onActivated(state.latestFrame, state.selectedCarId);
            }
        });
    });
}

function setupTrackView() {
    try {
        state.trackView = new SilverstoneTrackView(el.canvasHost, (carId) => selectCar(carId));
    } catch (err) {
        el.canvasHost.innerHTML =
            '<div style="padding:20px;color:#98a4b7;font-family:monospace;">3D viewport unavailable: ' +
            escapeHtml(err.message) + '</div>';
    }

    el.btnCamIso.addEventListener('click', () => {
        el.btnCamIso.classList.add('active');
        el.btnCamTop.classList.remove('active');
        state.trackView?.setCameraMode('iso');
    });

    el.btnCamTop.addEventListener('click', () => {
        el.btnCamTop.classList.add('active');
        el.btnCamIso.classList.remove('active');
        state.trackView?.setCameraMode('top');
    });
}

function setupControls() {
    // Live driver radio submission -> POST /api/radio
    el.radioForm.addEventListener('submit', async (event) => {
        event.preventDefault();
        const rawText = el.radioInput.value.trim();
        if (!rawText) return;
        el.radioInput.value = '';
        await postJson('/api/radio', {
            carId: state.selectedCarId,
            rawText
        });
    });

    // Quick 1-click driver radio presets
    document.querySelectorAll('.preset-link').forEach((btn) => {
        btn.addEventListener('click', async () => {
            const rawText = btn.dataset.radio;
            if (!rawText) return;
            await postJson('/api/radio', {
                carId: state.selectedCarId,
                rawText
            });
        });
    });

    // Middle StrategyAdvisor live plug/unplug -> POST /api/advisor/toggle
    el.advisorToggle.addEventListener('change', async () => {
        await postJson('/api/advisor/toggle', {
            enabled: el.advisorToggle.checked
        });
    });

    // Bottom Race Control buttons -> POST /api/scenario
    const scenarioButtons = [
        el.ctrlRain, el.ctrlSc, el.ctrlPit, el.ctrlFuel, el.ctrlPuncture, el.ctrlPlayPause
    ];
    scenarioButtons.forEach((btn) => {
        btn.addEventListener('click', async () => {
            const action = btn.dataset.action;
            const frame = await postJson('/api/scenario', {
                action,
                carId: state.selectedCarId
            });
            if (frame && frame.trackStatus) {
                handleFrame(frame);
            }
        });
    });

    el.ctrlCarCount.addEventListener('change', async () => {
        const count = Number(el.ctrlCarCount.value);
        const frame = await postJson('/api/scenario', {
            action: 'SET_CARS',
            value: count
        });
        if (frame && frame.trackStatus) {
            handleFrame(frame);
        }
    });
}

async function fetchInitialState() {
    try {
        const res = await fetch('/api/state');
        if (res.ok) {
            handleFrame(await res.json());
        }
    } catch (_) {
        // Stream will populate when connected
    }
}

function connectWebSocket() {
    const protocol = window.location.protocol === 'https:' ? 'wss:' : 'ws:';
    const url = `${protocol}//${window.location.host}/ws/telemetry`;
    setStreamStatus('CONNECTING', 'text-muted');

    try {
        const ws = new WebSocket(url);
        state.ws = ws;

        ws.onopen = () => setStreamStatus('WS LIVE', 'text-ok');
        ws.onmessage = (evt) => {
            try {
                handleFrame(JSON.parse(evt.data));
            } catch (_) {
                // Ignore malformed partial frames
            }
        };
        ws.onerror = () => {
            ws.close();
        };
        ws.onclose = () => {
            setStreamStatus('RECONNECTING', 'text-warn');
            connectSseFallback();
        };
    } catch (_) {
        connectSseFallback();
    }
}

function connectSseFallback() {
    if (state.sse) return;
    try {
        const sse = new EventSource('/api/stream');
        state.sse = sse;
        sse.addEventListener('frame', (evt) => {
            setStreamStatus('SSE LIVE', 'text-ok');
            try {
                handleFrame(JSON.parse(evt.data));
            } catch (_) {
                // Ignore malformed frame
            }
        });
        sse.onerror = () => {
            setStreamStatus('OFFLINE', 'text-danger');
            sse.close();
            state.sse = null;
            setTimeout(connectWebSocket, 2000);
        };
    } catch (_) {
        setTimeout(connectWebSocket, 2000);
    }
}

function setStreamStatus(label, cssClass) {
    el.hdrStream.textContent = label;
    el.hdrStream.className = `mono-val ${cssClass}`;
}

export function selectCar(carId) {
    state.selectedCarId = carId;
    state.trackView?.setSelectedCar(carId);
    if (state.latestFrame) {
        renderAll(state.latestFrame);
    }
}

function handleFrame(frame) {
    if (!frame || !frame.trackStatus) return;
    state.latestFrame = frame;

    const cars = frame.cars || [];
    if (cars.length > 0 && !cars.some((c) => c.carId === state.selectedCarId)) {
        state.selectedCarId = cars[0].carId;
        state.trackView?.setSelectedCar(state.selectedCarId);
    }

    renderAll(frame);
}

function renderAll(frame) {
    renderHeaderAndControls(frame);
    renderCarSelector(frame.cars || []);
    state.trackView?.updateFrame(frame);

    const selectedCar = (frame.cars || []).find((c) => c.carId === state.selectedCarId);
    if (selectedCar) {
        renderAgenticPipeline(selectedCar, frame.middleAdvisorEnabled);
    }

    if (state.studioModule && state.studioModule.updateFrame) {
        state.studioModule.updateFrame(frame, state.selectedCarId);
    }
}

function renderHeaderAndControls(frame) {
    const status = frame.trackStatus;
    el.hdrFlag.textContent = status.flag;
    el.hdrFlag.className = `flag-indicator flag-${status.flag.toLowerCase()}`;

    el.hdrPit.textContent = status.pitOpen ? 'OPEN' : 'CLOSED';
    el.hdrPit.className = `mono-val ${status.pitOpen ? 'text-ok' : 'text-danger'}`;

    el.hdrWetness.textContent = `${Math.round(status.wetness)}%`;
    el.hudWorkerCount.textContent = `${(frame.activeWorkerThreads || []).length} ACTIVE`;

    el.advisorToggle.checked = Boolean(frame.middleAdvisorEnabled);

    el.ctrlRain.classList.toggle('active', status.wetness >= 30);
    el.ctrlSc.classList.toggle('active', status.flag === 'SC' || status.flag === 'VSC');
    el.ctrlPit.classList.toggle('active-danger', !status.pitOpen);
    el.ctrlPit.textContent = status.pitOpen ? 'CLOSE PIT LANE' : 'REOPEN PIT LANE';
    el.ctrlPlayPause.textContent = frame.paused ? 'RESUME' : 'PAUSE';
    el.ctrlPlayPause.classList.toggle('active', Boolean(frame.paused));

    const carCount = (frame.cars || []).length;
    if (carCount >= 2 && carCount <= 8 && Number(el.ctrlCarCount.value) !== carCount) {
        el.ctrlCarCount.value = String(carCount);
    }
}

function renderCarSelector(cars) {
    el.carSelectorBar.innerHTML = '';
    cars.forEach((car) => {
        const compound = (car.telemetry?.['tire.compound'] || 'MEDIUM').toLowerCase();
        const hasVeto = Boolean(car.latestReport?.activeVetoes?.length);

        const btn = document.createElement('button');
        btn.type = 'button';
        btn.className = 'car-chip'
            + (car.carId === state.selectedCarId ? ' selected' : '')
            + (hasVeto ? ' has-veto' : '');
        btn.innerHTML = `<span class="compound-dot compound-${compound}"></span>${escapeHtml(car.driverCode)} <span class="text-muted">${escapeHtml(car.carId)}</span>`;
        btn.addEventListener('click', () => selectCar(car.carId));
        el.carSelectorBar.appendChild(btn);
    });
}

function renderAgenticPipeline(car, middleAdvisorEnabled) {
    const t = car.telemetry || {};
    const compound = String(t['tire.compound'] || 'MEDIUM');
    const wear = Number(t['tire.wear'] || 0);
    const fuelKg = Number(t['fuel.kg'] || 0);
    const ersPct = Number(t['ers.battery_pct'] || 0);
    const pressure = Number(t['tire.pressure_psi'] || 22.0);
    const gapAhead = Number(t['race.gap_ahead'] || 0);

    // Header
    el.selCompoundDot.className = `compound-dot compound-${compound.toLowerCase()}`;
    el.selCarId.textContent = car.carId;
    el.selDriverCode.textContent = car.driverCode;
    el.selLap.textContent = `LAP ${car.lap} / 52`;
    el.selTrackState.textContent = car.inPit ? 'IN PIT LANE' : 'ON TRACK';
    el.selTrackState.className = `state-tag ${car.inPit ? 'in-pit' : ''}`;
    if (el.ctrlCarTargetLbl) {
        el.ctrlCarTargetLbl.textContent = `INJECT ON ${car.driverCode}`;
    }

    // Stage 1: Perceive
    el.pWear.textContent = `${wear.toFixed(1)}%`;
    el.pWear.className = `metric-val mono-val ${wear >= 75 ? 'text-danger' : wear >= 55 ? 'text-warn' : ''}`;
    el.pFuel.textContent = `${fuelKg.toFixed(1)} kg`;
    el.pErs.textContent = `${Math.round(ersPct)}%`;
    el.pPressure.textContent = `${pressure.toFixed(1)} psi`;
    el.pPressure.className = `metric-val mono-val ${pressure <= 17.5 ? 'text-danger' : ''}`;
    el.pGap.textContent = `+${gapAhead.toFixed(2)}s`;
    el.pCompound.textContent = compound;

    // Stage 2: Reason (Gemini)
    const radio = car.latestRadio || { extractedTag: 'NONE', source: 'FALLBACK', latencyMs: 0 };
    const advisor = car.latestAdvisor || {
        enabled: middleAdvisorEnabled,
        recommendedAction: 'BYPASSED',
        rationale: 'Middle StrategyAdvisor disabled.',
        source: 'DISABLED',
        latencyMs: 0
    };
    el.rRadioTag.textContent = t['radio.tag'] || radio.extractedTag || 'NONE';
    el.rRadioSrc.textContent = `${radio.source} · ${radio.latencyMs}ms`;
    el.rAdvisorAction.textContent = advisor.recommendedAction || 'BYPASSED';
    el.rAdvisorSrc.textContent = `${advisor.source} · ${advisor.latencyMs}ms`;
    el.rAdvisorRationale.textContent = advisor.rationale || 'No advisory rationale.';

    // Stage 3: Verify (TurboDSL)
    const report = car.latestReport || {};
    const safetyRules = report.triggeredSafetyRules || [];
    const strategyRules = report.triggeredStrategyRules || [];
    const activeVetoes = report.activeVetoes || [];
    const vetoedActions = report.vetoedActions || [];

    el.vSafetyRules.textContent = safetyRules.length ? safetyRules.join(', ') : 'All 6 FIA safety checks clear';
    el.vStrategyRules.textContent = strategyRules.length ? strategyRules.join(', ') : 'No tactical override needed';

    // Plain-English live Agentic summary banner
    if (el.agentNarrative) {
        if (vetoedActions.length > 0) {
            const v = vetoedActions[0];
            el.agentNarrative.textContent =
                `SAFETY VETO on ${car.driverCode}: ${v.blockedByVeto} blocked ${v.actionType} from ${v.ruleName} — unsafe move prevented.`;
            el.agentNarrative.className = 'agent-narrative state-veto';
        } else if (activeVetoes.length > 0) {
            el.agentNarrative.textContent =
                `GUARDRAIL ACTIVE on ${car.driverCode}: ${safetyRules.join(', ')} enforces [${activeVetoes.join(', ')}] veto.`;
            el.agentNarrative.className = 'agent-narrative state-veto';
        } else if (safetyRules.length > 0 || strategyRules.length > 0) {
            const triggered = [...safetyRules, ...strategyRules].join(', ');
            el.agentNarrative.textContent =
                `AUTONOMOUS ACTION on ${car.driverCode}: Verified ${triggered} — executing approved pit-wall command.`;
            el.agentNarrative.className = 'agent-narrative state-action';
        } else {
            const advisorNote = advisor.enabled
                ? `Advisor suggests ${advisor.recommendedAction}.`
                : 'Flip ADVISOR on to enable AI commentary, or trigger a scenario below.';
            el.agentNarrative.textContent =
                `${car.driverCode} cruising on Lap ${car.lap} (${compound}, ${wear.toFixed(0)}% wear) — all FIA checks clear. ${advisorNote}`;
            el.agentNarrative.className = 'agent-narrative';
        }
    }

    if (activeVetoes.length > 0 || vetoedActions.length > 0) {
        const lines = [];
        if (activeVetoes.length) {
            lines.push(`ACTIVE VETOES: ${activeVetoes.join(', ')}`);
        }
        vetoedActions.forEach((v) => {
            lines.push(`BLOCKED ${v.actionType}(${(v.arguments || []).join(', ')}) from ${v.ruleName} [by ${v.blockedByVeto}] — conflicting strategy radio silenced.`);
        });
        el.vetoBannerBody.textContent = lines.join(' | ');
        el.vetoAlertBox.classList.remove('hidden');
    } else {
        el.vetoAlertBox.classList.add('hidden');
    }

    // Stage 4: Act
    const executed = (report.executedActions || []).filter((a) => a.actionType !== 'RADIO');
    if (executed.length > 0) {
        el.actCommands.textContent = executed
            .map((a) => `${a.actionType}(${(a.arguments || []).join(', ')})`)
            .join(' · ');
    } else {
        el.actCommands.textContent = 'HOLD TRACK POSITION · BALANCED';
    }

    const radioMessages = report.radioMessages || [];
    if (radioMessages.length > 0) {
        el.actRadio.textContent = radioMessages
            .map((m) => `[${m.ruleType} P${m.priority}] "${m.message}"`)
            .join(' | ');
    } else {
        el.actRadio.textContent = 'No engineer radio transmission this cycle.';
    }
}

export function registerStudioModule(studioModule) {
    state.studioModule = studioModule;
    if (state.latestFrame && studioModule.updateFrame) {
        studioModule.updateFrame(state.latestFrame, state.selectedCarId);
    }
}

async function postJson(url, payload) {
    try {
        const res = await fetch(url, {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify(payload)
        });
        if (!res.ok) return null;
        return await res.json();
    } catch (_) {
        return null;
    }
}

function escapeHtml(text) {
    return String(text)
        .replace(/&/g, '&amp;')
        .replace(/</g, '&lt;')
        .replace(/>/g, '&gt;')
        .replace(/"/g, '&quot;');
}

init();
