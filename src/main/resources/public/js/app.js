/**
 * TurboLogic Pit-Wall Controller:
 * - Connects to WS /ws/telemetry (with automatic SSE /api/stream fallback).
 * - Preserves DOM stability on car-selector chips so live car switching works at 60fps.
 * - Formats Stage 03 (Verify) & Stage 04 (Act) into clean F1 Pit-Wall race-engineer output.
 * - Powers composable track/car controls, 1-click explained Demo Scenarios, playback speed,
 *   and the expandable all-26-fields telemetry drawer.
 */
import { SilverstoneTrackView } from './silverstone3d.js';

const DEMO_DESCRIPTIONS = {
    S06_PUNCTURE_FUSION:
        'S06 · Drops tyre pressure to 15.5 psi + sends driver puncture radio → Watch Perceive → Reason → Verify → 4.5s Pit Box tyre swap.',
    S03_FUEL_VETO_OVERCUT:
        'S03 · Drops fuel -1.4 kg short while rival rejoins traffic → Watch TurboDSL VETO PUSH_MODE and silence strategy radio while keeping HOLD_POSITION.',
    S04_PIT_CLOSED_RED_FLAG:
        'S04 · Sets RED FLAG + PIT LANE CLOSED on 12-lap tyres → Watch PIT_CALL Safety Veto block Red Flag free tyre swap and silence strategy radio.',
    S01_UNDERCUT:
        'S01 · Sets 70% worn Mediums within 1.7s of car ahead with clean exit → Fires CleanAirUndercutAttack + RecursivePitPlanner stop window.',
    S07_STINT_CAP:
        'S07 · Sets Pirelli mandatory 27-lap cap at 26/27 laps → Triggers both MandatoryStintCapInvariant and RecursivePitPlanner immediate box call.',
    S08_TWO_COMPOUND:
        'S08 · Jumps to Lap 49/52 with only 1 dry compound used → Forces FIA Two-Compound compliance stop onto an alternate dry slick.',
    S09_HEAVY_RAIN:
        'S09 · Starts 48% Silverstone rain shower on slick tyres → Watch BOOST_MODE Safety Veto + WetCrossoverToIntermediates box call.',
    S10_SC_CHEAP_STOP:
        'S10 · Deploys Safety Car with 56% worn Mediums → Triggers SafetyCarCheapStopWindow + RecursivePitPlanner cheap stop onto Hards.',
    S11_OVERTAKE_ATTACK:
        'S11 · Closes gap ahead to 0.68s with 76% ERS on Green track → Fires pure on-track OvertakeModeDeployment (no pit stop).',
    S12_GRAINING_STAY_OUT:
        'S12 · Driver radios "Front tyres graining!" while temps & wear are healthy → Engine cross-checks sensors and orders STAY OUT · Manage Graining.',
    RESET_CLEAN:
        'Reset · Restores dry GREEN Silverstone track, open pit lane, 1x speed, and healthy telemetry across all active cars.'
};

const CANONICAL_KEYS_ORDERED = [
    'track.flag', 'track.pit_open', 'track.wetness', 'track.low_grip',
    'fuel.kg', 'fuel.burn_per_lap', 'fuel.saving_active',
    'race.laps_left', 'race.is_wet_race', 'race.gap_ahead', 'race.gap_behind',
    'race.rejoin_traffic', 'race.rival_just_pitted', 'race.rival_in_traffic',
    'tire.compound', 'tire.wear', 'tire.pressure_psi', 'tire.carcass_temp',
    'tire.laps_on_set', 'tire.stint_cap', 'tire.dry_compounds_used',
    'ers.battery_pct', 'radio.tag',
    'telemetry.sector_loss_sec', 'telemetry.dry_line_formed', 'telemetry.lap_delta'
];

const state = {
    selectedCarId: 'CAR-01',
    latestFrame: null,
    activeTab: 'live',
    trackView: null,
    studioModule: null,
    carChipEls: new Map(),
    customSelects: new Map(),
    lastOrderByCar: new Map(),
    drawerOpen: false,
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

    pWear: document.getElementById('p-wear'),
    pFuel: document.getElementById('p-fuel'),
    pErs: document.getElementById('p-ers'),
    pPressure: document.getElementById('p-pressure'),
    pGap: document.getElementById('p-gap'),
    pCompound: document.getElementById('p-compound'),

    btnToggle26Fields: document.getElementById('btn-toggle-26fields'),
    drawer26: document.getElementById('telemetry-26-drawer'),
    drawer26Grid: document.getElementById('telemetry-26-drawer-grid'),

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

    ctrlFlag: document.getElementById('ctrl-flag'),
    ctrlRain: document.getElementById('ctrl-rain'),
    ctrlPit: document.getElementById('ctrl-pit'),
    ctrlCarTargetLbl: document.getElementById('ctrl-car-target-lbl'),
    ctrlCarFaults: document.getElementById('ctrl-car-faults'),
    ctrlCarFaultsTrigger: document.getElementById('ctrl-car-faults-trigger'),
    ctrlCarFaultsLabel: document.getElementById('ctrl-car-faults-label'),
    ctrlCarFaultsMenu: document.getElementById('ctrl-car-faults-menu'),
    ctrlDemoSelect: document.getElementById('ctrl-demo-select'),
    ctrlDemoRun: document.getElementById('ctrl-demo-run'),
    demoPreviewStrip: document.getElementById('demo-scenario-preview'),
    ctrlPlayPause: document.getElementById('ctrl-playpause'),
    ctrlReset: document.getElementById('ctrl-reset'),
    ctrlSpeed: document.getElementById('ctrl-speed'),
    ctrlCarCount: document.getElementById('ctrl-car-count')
};

function init() {
    setupTabs();
    setupCustomDropdowns();
    setupTrackView();
    setupControls();
    fetchInitialState();
    connectWebSocket();
}

function closeAllDropdowns() {
    for (const entry of state.customSelects.values()) {
        entry.wrapper.classList.remove('open');
        entry.trigger.setAttribute('aria-expanded', 'false');
    }
    if (el.ctrlCarFaults) {
        el.ctrlCarFaults.classList.remove('open');
        el.ctrlCarFaultsTrigger?.setAttribute('aria-expanded', 'false');
    }
}

/**
 * Replaces native OS <select> popups with sleek dark Pit-Wall upward-opening menus
 * while keeping underlying <select> elements synced for value/change events.
 */
function setupCustomDropdowns() {
    const closeAll = closeAllDropdowns;

    document.querySelectorAll('select.pw-select').forEach((selectEl) => {
        selectEl.classList.add('pw-select-hidden');

        const wrapper = document.createElement('div');
        wrapper.className = 'pw-dd'
            + (selectEl.classList.contains('pw-select-wide') ? ' pw-dd-wide' : '')
            + (selectEl.closest('.control-group-right') ? ' align-right' : '');

        const trigger = document.createElement('button');
        trigger.type = 'button';
        trigger.className = 'pw-dd-trigger';
        trigger.setAttribute('aria-haspopup', 'listbox');
        trigger.setAttribute('aria-expanded', 'false');
        trigger.innerHTML = '<span class="pw-dd-label"></span><span class="pw-dd-caret">▴</span>';

        const menu = document.createElement('div');
        menu.className = 'pw-dd-menu';
        menu.setAttribute('role', 'listbox');

        const optionButtons = [];
        Array.from(selectEl.options).forEach((opt) => {
            const btn = document.createElement('button');
            btn.type = 'button';
            btn.className = 'pw-dd-option';
            btn.dataset.value = opt.value;
            btn.innerHTML = `<span class="pw-dd-dot"></span><span>${escapeHtml(opt.textContent)}</span>`;
            btn.addEventListener('pointerdown', (e) => {
                e.preventDefault();
                e.stopPropagation();
                if (selectEl.value !== opt.value) {
                    selectEl.value = opt.value;
                    selectEl.dispatchEvent(new Event('change', { bubbles: true }));
                }
                syncCustomSelect(selectEl);
                closeAll();
            });
            menu.appendChild(btn);
            optionButtons.push(btn);
        });

        trigger.addEventListener('pointerdown', (e) => {
            e.preventDefault();
            e.stopPropagation();
            const wasOpen = wrapper.classList.contains('open');
            closeAll();
            if (!wasOpen) {
                wrapper.classList.add('open');
                trigger.setAttribute('aria-expanded', 'true');
            }
        });

        wrapper.appendChild(trigger);
        wrapper.appendChild(menu);
        selectEl.parentNode.insertBefore(wrapper, selectEl.nextSibling);

        state.customSelects.set(selectEl, {
            wrapper,
            trigger,
            labelEl: trigger.querySelector('.pw-dd-label'),
            optionButtons
        });
        syncCustomSelect(selectEl);
    });

    document.addEventListener('pointerdown', () => closeAll());
    document.addEventListener('keydown', (e) => {
        if (e.key === 'Escape') closeAll();
    });
}

function syncCustomSelect(selectEl) {
    const entry = state.customSelects.get(selectEl);
    if (!entry) return;
    const selectedOpt = selectEl.options[selectEl.selectedIndex];
    entry.labelEl.textContent = selectedOpt ? selectedOpt.textContent : selectEl.value;
    entry.optionButtons.forEach((btn) => {
        btn.classList.toggle('active', btn.dataset.value === selectEl.value);
    });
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
            if (target === 'studio' && state.studioModule?.onActivated) {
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
            '<div style="padding:20px;color:#b8c4d6;font-family:monospace;">3D viewport unavailable: ' +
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
    // Expandable 26-field telemetry drawer toggle
    el.btnToggle26Fields.addEventListener('click', () => {
        state.drawerOpen = !state.drawerOpen;
        el.drawer26.classList.toggle('hidden', !state.drawerOpen);
        el.btnToggle26Fields.setAttribute('aria-expanded', String(state.drawerOpen));
        el.btnToggle26Fields.textContent = state.drawerOpen ? 'HIDE 26 FIELDS ▴' : 'ALL 26 FIELDS ▾';
        if (state.drawerOpen && state.latestFrame) {
            const car = (state.latestFrame.cars || []).find((c) => c.carId === state.selectedCarId);
            if (car) render26FieldDrawer(car.telemetry || {});
        }
    });

    // Live driver radio submission -> POST /api/radio
    el.radioForm.addEventListener('submit', async (event) => {
        event.preventDefault();
        const rawText = el.radioInput.value.trim();
        if (!rawText) return;
        el.radioInput.value = '';
        await postJson('/api/radio', { carId: state.selectedCarId, rawText });
    });

    document.querySelectorAll('.preset-link').forEach((btn) => {
        btn.addEventListener('click', async () => {
            const rawText = btn.dataset.radio;
            if (!rawText) return;
            await postJson('/api/radio', { carId: state.selectedCarId, rawText });
        });
    });

    // Middle StrategyAdvisor live plug/unplug
    el.advisorToggle.addEventListener('change', async () => {
        await postJson('/api/advisor/toggle', { enabled: el.advisorToggle.checked });
    });

    // Composable Track Controls
    el.ctrlFlag.addEventListener('change', async () => {
        const frame = await postJson('/api/scenario', { action: 'SET_FLAG', value: el.ctrlFlag.value });
        if (frame?.trackStatus) handleFrame(frame);
    });

    [el.ctrlRain, el.ctrlPit, el.ctrlPlayPause].forEach((btn) => {
        btn.addEventListener('click', async () => {
            const frame = await postJson('/api/scenario', {
                action: btn.dataset.action,
                carId: state.selectedCarId
            });
            if (frame?.trackStatus) handleFrame(frame);
        });
    });

    // Stackable Car Faults Checklist Popover (stays open while stacking multiple faults)
    el.ctrlCarFaultsTrigger.addEventListener('pointerdown', (e) => {
        e.preventDefault();
        e.stopPropagation();
        const wasOpen = el.ctrlCarFaults.classList.contains('open');
        closeAllDropdowns();
        if (!wasOpen) {
            el.ctrlCarFaults.classList.add('open');
            el.ctrlCarFaultsTrigger.setAttribute('aria-expanded', 'true');
        }
    });

    el.ctrlCarFaultsMenu.addEventListener('pointerdown', (e) => {
        e.stopPropagation();
    });

    el.ctrlCarFaultsMenu.querySelectorAll('[data-fault]').forEach((btn) => {
        btn.addEventListener('pointerdown', async (e) => {
            e.preventDefault();
            e.stopPropagation();
            const action = btn.dataset.fault;
            if (action === 'RESTORE_CAR') {
                state.lastOrderByCar.delete(state.selectedCarId);
                closeAllDropdowns();
            }
            const frame = await postJson('/api/scenario', {
                action,
                carId: state.selectedCarId
            });
            if (frame?.trackStatus) handleFrame(frame);
        });
    });

    // Dedicated Reset Race Button
    el.ctrlReset.addEventListener('click', async () => {
        state.lastOrderByCar.clear();
        const frame = await postJson('/api/scenario', {
            action: 'APPLY_SCENARIO',
            carId: state.selectedCarId,
            value: 'RESET_CLEAN'
        });
        if (frame?.trackStatus) handleFrame(frame);
    });

    // Explained 1-Click Demo Scenarios
    const updateDemoPreview = () => {
        const key = el.ctrlDemoSelect.value;
        el.demoPreviewStrip.textContent = DEMO_DESCRIPTIONS[key] || '';
    };
    el.ctrlDemoSelect.addEventListener('change', updateDemoPreview);
    updateDemoPreview();

    el.ctrlDemoRun.addEventListener('click', async () => {
        const scenarioId = el.ctrlDemoSelect.value;
        if (scenarioId === 'RESET_CLEAN') {
            state.lastOrderByCar.clear();
        }
        const frame = await postJson('/api/scenario', {
            action: 'APPLY_SCENARIO',
            carId: state.selectedCarId,
            value: scenarioId
        });
        if (frame?.trackStatus) handleFrame(frame);
    });

    // Playback Speed Multiplier
    el.ctrlSpeed.addEventListener('change', async () => {
        const speed = Number(el.ctrlSpeed.value);
        const frame = await postJson('/api/scenario', { action: 'SET_SPEED', value: speed });
        if (frame?.trackStatus) handleFrame(frame);
    });

    // Adaptive Car Count (2..8)
    el.ctrlCarCount.addEventListener('change', async () => {
        const count = Number(el.ctrlCarCount.value);
        const frame = await postJson('/api/scenario', { action: 'SET_CARS', value: count });
        if (frame?.trackStatus) handleFrame(frame);
    });
}

async function fetchInitialState() {
    try {
        const res = await fetch('/api/state');
        if (res.ok) handleFrame(await res.json());
    } catch (_) {
        // Stream will populate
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
            try { handleFrame(JSON.parse(evt.data)); } catch (_) {}
        };
        ws.onerror = () => ws.close();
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
            try { handleFrame(JSON.parse(evt.data)); } catch (_) {}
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
    renderCarSelectorStable(frame.cars || []);
    state.trackView?.updateFrame(frame);

    const selectedCar = (frame.cars || []).find((c) => c.carId === state.selectedCarId);
    if (selectedCar) {
        renderAgenticPipeline(selectedCar, frame.middleAdvisorEnabled);
    }

    if (state.studioModule?.updateFrame) {
        state.studioModule.updateFrame(frame, state.selectedCarId);
    }
}

function renderHeaderAndControls(frame) {
    const status = frame.trackStatus;
    const cars = frame.cars || [];
    const allFinished = cars.length > 0 && cars.every((c) => Number(c.telemetry?.['race.laps_left'] ?? 1) <= 0);

    if (allFinished) {
        el.hdrFlag.textContent = 'CHECKERED';
        el.hdrFlag.className = 'flag-indicator flag-checkered';
    } else {
        el.hdrFlag.textContent = status.flag;
        el.hdrFlag.className = `flag-indicator flag-${status.flag.toLowerCase()}`;
    }

    el.hdrPit.textContent = status.pitOpen ? 'OPEN' : 'CLOSED';
    el.hdrPit.className = `mono-val ${status.pitOpen ? 'text-ok' : 'text-danger'}`;
    el.hdrWetness.textContent = `${Math.round(status.wetness)}%`;
    el.hudWorkerCount.textContent = `${(frame.activeWorkerThreads || []).length} ACTIVE`;

    el.advisorToggle.checked = Boolean(frame.middleAdvisorEnabled);

    if (el.ctrlFlag.value !== status.flag) {
        el.ctrlFlag.value = status.flag;
        syncCustomSelect(el.ctrlFlag);
    }

    el.ctrlRain.classList.toggle('active', status.wetness >= 30);
    el.ctrlPit.classList.toggle('active-danger', !status.pitOpen);
    el.ctrlPit.textContent = status.pitOpen ? 'CLOSE PIT' : 'OPEN PIT';
    el.ctrlPlayPause.textContent = frame.paused ? 'RESUME' : 'PAUSE';
    el.ctrlPlayPause.classList.toggle('active', Boolean(frame.paused));

    const speedStr = String(frame.speedMultiplier ?? 1).replace(/\.0$/, '');
    if (el.ctrlSpeed.value !== speedStr) {
        el.ctrlSpeed.value = speedStr;
        syncCustomSelect(el.ctrlSpeed);
    }

    const carCount = (frame.cars || []).length;
    if (carCount >= 2 && carCount <= 8 && Number(el.ctrlCarCount.value) !== carCount) {
        el.ctrlCarCount.value = String(carCount);
        syncCustomSelect(el.ctrlCarCount);
    }
}

/**
 * Updates car selector chips in-place without destroying DOM nodes on every frame,
 * guaranteeing instant live car switching while the simulation is running.
 */
function renderCarSelectorStable(cars) {
    const activeIds = new Set(cars.map((c) => c.carId));
    for (const [id, btn] of state.carChipEls.entries()) {
        if (!activeIds.has(id)) {
            btn.remove();
            state.carChipEls.delete(id);
        }
    }

    cars.forEach((car) => {
        let btn = state.carChipEls.get(car.carId);
        if (!btn) {
            btn = document.createElement('button');
            btn.type = 'button';
            btn.className = 'car-chip';
            btn.innerHTML = '<span class="compound-dot"></span><span class="chip-drv"></span> <span class="text-muted chip-id"></span>';
            btn.addEventListener('pointerdown', (e) => {
                e.preventDefault();
                selectCar(car.carId);
            });
            el.carSelectorBar.appendChild(btn);
            state.carChipEls.set(car.carId, btn);
        }

        const compound = (car.telemetry?.['tire.compound'] || 'MEDIUM').toLowerCase();
        const hasVeto = Boolean(car.latestReport?.activeVetoes?.length);
        btn.classList.toggle('selected', car.carId === state.selectedCarId);
        btn.classList.toggle('has-veto', hasVeto);

        const dot = btn.querySelector('.compound-dot');
        dot.className = `compound-dot compound-${compound}`;
        btn.querySelector('.chip-drv').textContent = car.driverCode;
        btn.querySelector('.chip-id').textContent = car.carId;
    });
}

function renderAgenticPipeline(car, middleAdvisorEnabled) {
    const t = car.telemetry || {};
    const compound = String(t['tire.compound'] || 'MEDIUM');
    const wear = Number(t['tire.wear'] || 0);
    const fuelKg = Number(t['fuel.kg'] || 0);
    const burnPerLap = Number(t['fuel.burn_per_lap'] || 1.6);
    const lapsLeft = Number(t['race.laps_left'] || 0);
    const fuelMargin = fuelKg - ((lapsLeft * burnPerLap) + 1.2);
    const ersPct = Number(t['ers.battery_pct'] || 0);
    const pressure = Number(t['tire.pressure_psi'] || 22.0);
    const gapAhead = Number(t['race.gap_ahead'] || 0);

    // Header
    const raceFinished = lapsLeft <= 0;
    el.selCompoundDot.className = `compound-dot compound-${compound.toLowerCase()}`;
    el.selCarId.textContent = car.carId;
    el.selDriverCode.textContent = car.driverCode;
    el.selLap.textContent = `LAP ${car.lap} / 52`;
    if (raceFinished) {
        el.selTrackState.textContent = 'CHECKERED';
        el.selTrackState.className = 'state-tag finished';
    } else {
        el.selTrackState.textContent = car.inPit ? 'IN PIT LANE' : 'ON TRACK';
        el.selTrackState.className = `state-tag ${car.inPit ? 'in-pit' : ''}`;
    }
    el.ctrlCarTargetLbl.textContent = `CAR ${car.driverCode}`;
    syncCarFaultChecklist(t, fuelMargin, wear, pressure, ersPct);

    // Stage 1: Perceive (6 headline cards with explicit fuel margin)
    el.pWear.textContent = `${wear.toFixed(1)}%`;
    el.pWear.className = `metric-val mono-val ${wear >= 70 ? 'text-danger' : wear >= 55 ? 'text-warn' : ''}`;

    const marginSign = fuelMargin >= 0 ? '+' : '';
    el.pFuel.textContent = `${fuelKg.toFixed(1)} (${marginSign}${fuelMargin.toFixed(1)})`;
    el.pFuel.className = `metric-val mono-val ${fuelMargin < 0 ? 'text-danger' : fuelMargin < 2.0 ? 'text-warn' : ''}`;

    el.pErs.textContent = `${Math.round(ersPct)}%`;
    el.pErs.className = `metric-val mono-val ${ersPct <= 22 ? 'text-warn' : ''}`;
    el.pPressure.textContent = `${pressure.toFixed(1)} psi`;
    el.pPressure.className = `metric-val mono-val ${pressure <= 17.5 ? 'text-danger' : ''}`;
    el.pGap.textContent = `+${gapAhead.toFixed(2)}s`;
    el.pCompound.textContent = compound;

    if (state.drawerOpen) {
        render26FieldDrawer(t);
    }

    // Stage 2: Reason (Gemini / Fallback)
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
    el.rAdvisorAction.textContent = formatToken(advisor.recommendedAction || 'BYPASSED');
    el.rAdvisorSrc.textContent = `${advisor.source} · ${advisor.latencyMs}ms`;
    el.rAdvisorRationale.textContent = advisor.rationale || 'No advisory rationale.';

    // Stage 3: Verify (TurboDSL Guardrail — human-formatted)
    const report = car.latestReport || {};
    const safetyRules = report.triggeredSafetyRules || [];
    const strategyRules = report.triggeredStrategyRules || [];
    const activeVetoes = report.activeVetoes || [];
    const vetoedActions = report.vetoedActions || [];

    el.vSafetyRules.textContent = safetyRules.length
        ? safetyRules.map(humanizeRuleName).join(' · ')
        : 'All 6 FIA safety checks clear';
    el.vStrategyRules.textContent = strategyRules.length
        ? strategyRules.map(humanizeRuleName).join(' · ')
        : 'No tactical override needed';

    if (activeVetoes.length > 0 || vetoedActions.length > 0) {
        el.vetoBannerBody.innerHTML = '';
        if (activeVetoes.length) {
            const p = document.createElement('div');
            p.innerHTML = `<strong>Active Veto:</strong> ${escapeHtml(activeVetoes.map(formatToken).join(', '))}`;
            el.vetoBannerBody.appendChild(p);
        }
        vetoedActions.forEach((v) => {
            const p = document.createElement('div');
            p.innerHTML =
                `<strong>Blocked:</strong> ${escapeHtml(formatActionRecord(v.actionType, v.arguments))} `
                + `(from ${escapeHtml(humanizeRuleName(v.ruleName))}) — conflicting strategy radio silenced.`;
            el.vetoBannerBody.appendChild(p);
        });
        el.vetoAlertBox.classList.remove('hidden');
    } else {
        el.vetoAlertBox.classList.add('hidden');
    }

    // Stage 4: Act (live commands + sticky last executed order so resolved actions stay readable)
    const executed = (report.executedActions || []).filter((a) => a.actionType !== 'RADIO');
    const radioMessages = report.radioMessages || [];

    if (executed.length > 0 || radioMessages.length > 0) {
        const commandLines = executed.length > 0
            ? executed.map((a) => formatActionRecord(a.actionType, a.arguments))
            : ['HOLD TRACK POSITION · Balanced Mode'];
        const radioLines = radioMessages.map(
            (m) => `<strong>ENGINEER → ${escapeHtml(car.driverCode)}:</strong> "${escapeHtml(m.message)}"`
        );
        state.lastOrderByCar.set(car.carId, {
            lap: car.lap,
            commands: commandLines,
            radioHtml: radioLines.join('<br>')
        });

        el.actCommands.innerHTML =
            `<div class="act-stamp text-ok">ACTIVE ORDER · LAP ${car.lap}</div>`
            + commandLines.map((l) => `<div>${escapeHtml(l)}</div>`).join('');
        el.actRadio.innerHTML = radioLines.length > 0
            ? radioLines.join('<br>')
            : 'Silent execution (no engineer radio call required).';
    } else {
        const prior = state.lastOrderByCar.get(car.carId);
        if (prior) {
            el.actCommands.innerHTML =
                `<div class="act-stamp">LAST EXECUTED ORDER · LAP ${prior.lap} (RESOLVED)</div>`
                + prior.commands.map((l) => `<div>${escapeHtml(l)}</div>`).join('');
            el.actRadio.innerHTML = prior.radioHtml || 'No engineer radio recorded for last order.';
        } else {
            el.actCommands.textContent = 'HOLD TRACK POSITION · Balanced Mode';
            el.actRadio.textContent = 'No engineer radio transmission yet.';
        }
    }

    // Plain-English Live Agentic Summary
    if (vetoedActions.length > 0) {
        const v = vetoedActions[0];
        el.agentNarrative.textContent =
            `SAFETY VETO on ${car.driverCode}: ${formatToken(v.blockedByVeto)} blocked ${formatActionRecord(v.actionType, v.arguments)} (${humanizeRuleName(v.ruleName)}).`;
        el.agentNarrative.className = 'agent-narrative state-veto';
    } else if (activeVetoes.length > 0) {
        el.agentNarrative.textContent =
            `GUARDRAIL ACTIVE on ${car.driverCode}: ${safetyRules.map(humanizeRuleName).join(', ')} holding ${activeVetoes.map(formatToken).join(', ')} veto.`;
        el.agentNarrative.className = 'agent-narrative state-veto';
    } else if (safetyRules.length > 0 || strategyRules.length > 0) {
        const names = [...safetyRules, ...strategyRules].map(humanizeRuleName).join(', ');
        el.agentNarrative.textContent =
            `AUTONOMOUS ACTION on ${car.driverCode}: ${names} verified — executing approved pit-wall order.`;
        el.agentNarrative.className = 'agent-narrative state-action';
    } else if (raceFinished) {
        el.agentNarrative.textContent =
            `CHECKERED FLAG · ${car.driverCode} finished 52/52 laps at Silverstone (${compound}). Click RESET to start a fresh Grand Prix.`;
        el.agentNarrative.className = 'agent-narrative';
    } else {
        const advisorNote = advisor.enabled
            ? `Advisor recommends ${formatToken(advisor.recommendedAction)}.`
            : 'Stack faults in CAR menu or run a DEMO scenario below.';
        el.agentNarrative.textContent =
            `${car.driverCode} cruising Lap ${car.lap} (${compound}, ${wear.toFixed(0)}% wear, fuel ${marginSign}${fuelMargin.toFixed(1)} kg) — FIA checks clear. ${advisorNote}`;
        el.agentNarrative.className = 'agent-narrative';
    }
}

function syncCarFaultChecklist(telemetry, fuelMargin, wear, pressure, ersPct) {
    if (!el.ctrlCarFaultsMenu) return;
    const stintCap = Number(telemetry['tire.stint_cap'] || 0);
    const lapsOnSet = Number(telemetry['tire.laps_on_set'] || 0);
    const activeMap = {
        FUEL_CRITICAL: fuelMargin < 0,
        PUNCTURE: pressure <= 17.5 || telemetry['radio.tag'] === 'PUNCTURE',
        HIGH_WEAR: wear >= 65,
        STINT_CAP: stintCap > 0 && lapsOnSet >= stintCap - 1,
        RIVAL_OVERCUT: Boolean(telemetry['race.rival_just_pitted']) && Boolean(telemetry['race.rival_in_traffic']),
        LOW_ERS: ersPct <= 22
    };

    let activeCount = 0;
    el.ctrlCarFaultsMenu.querySelectorAll('.pw-check-item').forEach((item) => {
        const key = item.dataset.fault;
        const isActive = Boolean(activeMap[key]);
        if (isActive) activeCount++;
        item.classList.toggle('checked', isActive);
        const box = item.querySelector('.pw-check-box');
        if (box) box.textContent = isActive ? '✓' : '';
    });

    el.ctrlCarFaultsLabel.textContent = activeCount > 0
        ? `STACKED FAULTS (${activeCount})`
        : 'STACK FAULTS (0)';
    el.ctrlCarFaultsTrigger.classList.toggle('has-faults', activeCount > 0);
}

function render26FieldDrawer(telemetry) {
    el.drawer26Grid.innerHTML = CANONICAL_KEYS_ORDERED.map((key) => {
        const raw = telemetry[key];
        const formatted = typeof raw === 'number' && !Number.isInteger(raw) ? raw.toFixed(2) : String(raw ?? '—');
        return `<div class="t26-row"><span class="t26-key">${escapeHtml(key)}</span><span class="t26-val">${escapeHtml(formatted)}</span></div>`;
    }).join('');
}

function humanizeRuleName(camelName) {
    return String(camelName || '')
        .replace(/([a-z])([A-Z])/g, '$1 $2')
        .replace(/ERS /g, 'ERS ')
        .trim();
}

function formatToken(token) {
    return String(token || '')
        .replace(/_/g, ' ')
        .toLowerCase()
        .replace(/\b\w/g, (c) => c.toUpperCase());
}

function formatActionRecord(actionType, args) {
    const list = args || [];
    switch (actionType) {
        case 'VETO':
            return `VETO · Block ${formatToken(list[0] || '')}`;
        case 'ENFORCE':
            return `ENFORCE · ${formatToken(list[0] || '')}`;
        case 'PROPOSE_PIT':
            return `BOX THIS LAP · ${formatToken(list[0] || 'Pit')} → ${formatToken(list[1] || 'Fresh Set')}`;
        case 'SET_MODE':
            return `PU MODE · ${formatToken(list[0] || '')}`;
        case 'HOLD_POSITION':
            return `STAY OUT · ${formatToken(list[0] || 'Hold Track Position')}`;
        default:
            return `${actionType} ${list.join(', ')}`.trim();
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
