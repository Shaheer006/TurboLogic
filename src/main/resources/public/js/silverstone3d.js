/**
 * Authentic Silverstone Grand Prix 3/4 3D circuit renderer (Three.js):
 * - True-to-map 18-turn Silverstone GP spline + inner Pit Lane.
 * - Lightweight procedural canvas textures: varied British mown turf infield, grained asphalt
 *   with rubbered racing groove, gravel runoff traps, red/white kerbs, checkered Start/Finish line,
 *   staggered FIA grid boxes, 5-pod start gantry, Main Grandstand, and Silverstone Pit Wing.
 * - Glass-smooth 60fps constant-velocity interpolation locked to backend speed multiplier (zero stutter).
 * - Sculpted 3D F1 cars with compound wheel rims + stable click-on-pointerdown driver labels.
 */
import * as THREE from 'https://cdn.jsdelivr.net/npm/three@0.170.0/build/three.module.js';

const COMPOUND_COLORS = {
    SOFT: 0xe10600,
    MEDIUM: 0xf5c518,
    HARD: 0xe8edf2,
    INTERMEDIATE: 0x3fb950,
    WET: 0x2f81f7
};

const COMPOUND_CSS = {
    SOFT: '#e10600',
    MEDIUM: '#f5c518',
    HARD: '#e8edf2',
    INTERMEDIATE: '#3fb950',
    WET: '#2f81f7'
};

const CAR_LIVERY_COLORS = [
    0x1e5bc6, // VER
    0x00d2be, // HAM
    0xff8000, // NOR
    0xdc0000, // LEC
    0xf59600, // PIA
    0x6cd3bf, // RUS
    0x229971, // ALO
    0x3b82f6  // SAI
];

// Accurate 32-point closed Silverstone GP layout matching official FIA circuit map
const SILVERSTONE_POINTS = [
    [-9.5, -16.5], // Start/Finish on Hamilton Straight
    [-2.0, -10.5], // Hamilton Straight braking
    [-0.5, -7.5],  // T01 Abbey
    [-1.8, -1.5],  // T02 Farm
    [3.0, 4.5],    // T03 Village
    [-2.2, 6.8],   // T04 The Loop
    [-1.5, 9.6],   // Loop exit
    [3.5, 10.2],   // T05 Aintree
    [11.0, 2.5],   // Wellington Straight (DRS 1)
    [17.5, -5.0],  // Wellington end
    [18.5, -8.5],  // T06 Brooklands
    [13.8, -10.5], // T06-T07 Luffield entry
    [12.5, -14.2], // T07 Luffield hairpin
    [16.8, -16.2], // Luffield exit
    [22.8, -12.0], // T08 Woodcote
    [25.8, -3.5],  // Old Pit Straight
    [27.2, 7.5],   // T09 Copse entry
    [25.0, 12.2],  // T09 Copse apex
    [18.5, 14.0],  // Run to Maggotts
    [11.5, 14.8],  // T10 Maggotts
    [8.0, 17.5],   // T11 Maggotts right
    [3.5, 15.2],   // T12 Becketts left
    [-1.5, 18.8],  // T13 Becketts right
    [-6.8, 15.2],  // T14 Chapel exit
    [-15.5, 10.5], // Hangar Straight (DRS 2)
    [-23.5, 5.5],  // Speed Trap
    [-28.0, 0.8],  // T15 Stowe
    [-25.5, -4.5], // Stowe exit
    [-19.0, -9.2], // Vale approach
    [-15.5, -12.2],// T16 Vale right
    [-18.8, -15.2],// T17 Vale left
    [-14.5, -19.5] // T18 Club
];

const PIT_LANE_POINTS = [
    [-12.6, -16.2],
    [-9.5, -13.6],
    [-5.8, -10.5],
    [-2.4, -7.8]
];

const CORNER_LANDMARKS = [
    { name: 'START / WING', pos: [-5.8, 0.6, -18.8] },
    { name: 'ABBEY', pos: [2.6, 0.5, -7.8] },
    { name: 'LOOP', pos: [-5.8, 0.5, 7.2] },
    { name: 'WELLINGTON', pos: [12.5, 0.5, 4.2] },
    { name: 'LUFFIELD', pos: [14.5, 0.5, -18.5] },
    { name: 'COPSE', pos: [29.4, 0.5, 11.8] },
    { name: 'MAGGOTTS · BECKETTS', pos: [3.2, 0.5, 20.8] },
    { name: 'HANGAR', pos: [-17.5, 0.5, 13.0] },
    { name: 'STOWE', pos: [-31.0, 0.5, 1.0] },
    { name: 'CLUB', pos: [-16.6, 0.5, -21.8] }
];

const GRAVEL_TRAPS = [
    { x: -29.2, z: 1.4, rx: 3.8, rz: 5.0, rot: 0.2 },
    { x: 28.0, z: 12.8, rx: 3.6, rz: 4.2, rot: -0.4 },
    { x: 11.8, z: -16.6, rx: 3.3, rz: 2.7, rot: 0.3 },
    { x: -15.5, z: -21.2, rx: 3.5, rz: 2.2, rot: -0.2 },
    { x: 1.6, z: -8.6, rx: 2.6, rz: 2.2, rot: 0.1 }
];

export class SilverstoneTrackView {
    constructor(hostElement, onCarSelected) {
        this.host = hostElement;
        this.onCarSelected = onCarSelected;
        this.carMeshes = new Map();
        this.carMotion = new Map();
        this.carLabels = new Map();
        this.landmarkEls = [];
        this.selectedCarId = 'CAR-01';
        this.cameraMode = 'iso';
        this.isPaused = false;
        this.simSpeedMultiplier = 1.0;
        this.currentFlag = 'GREEN';
        this.currentWetness = 0.0;
        this.lastAnimTime = performance.now();

        this.raycaster = new THREE.Raycaster();
        this.pointer = new THREE.Vector2();

        this._initScene();
        this._buildTerrainAndCircuit();
        this._buildOverlayLayer();
        this._bindEvents();
        this._animate();
    }

    _initScene() {
        const width = Math.max(300, this.host.clientWidth);
        const height = Math.max(240, this.host.clientHeight);

        this.scene = new THREE.Scene();
        this.scene.background = new THREE.Color(0x0c1311);
        this.scene.fog = new THREE.Fog(0x0c1311, 95, 185);

        this.camera = new THREE.PerspectiveCamera(38, width / height, 0.5, 260);
        this.setCameraMode('iso');

        this.renderer = new THREE.WebGLRenderer({ antialias: true, powerPreference: 'high-performance' });
        this.renderer.setSize(width, height);
        this.renderer.setPixelRatio(Math.min(window.devicePixelRatio || 1, 2));

        this.host.innerHTML = '';
        this.host.appendChild(this.renderer.domElement);

        const hemi = new THREE.HemisphereLight(0xe2eef8, 0x1c3123, 0.92);
        this.scene.add(hemi);

        const sun = new THREE.DirectionalLight(0xfffcf5, 0.96);
        sun.position.set(28, 54, 30);
        this.scene.add(sun);

        const fill = new THREE.DirectionalLight(0x88a9c4, 0.34);
        fill.position.set(-38, 26, -28);
        this.scene.add(fill);
    }

    _buildTerrainAndCircuit() {
        // 1. Richer procedural British turf infield with natural meadow variation & mown strips
        const grassTex = this._createTurfTexture();
        const ground = new THREE.Mesh(
            new THREE.PlaneGeometry(160, 125),
            new THREE.MeshStandardMaterial({ map: grassTex, roughness: 0.96, metalness: 0.0 })
        );
        ground.rotation.x = -Math.PI / 2;
        ground.position.set(0, -0.08, 0);
        this.scene.add(ground);

        // 2. Gravel runoff traps around key braking zones
        const gravelTex = this._createGravelTexture();
        const gravelMat = new THREE.MeshStandardMaterial({ map: gravelTex, roughness: 0.98 });
        GRAVEL_TRAPS.forEach((trap) => {
            const mesh = new THREE.Mesh(new THREE.CircleGeometry(1, 24), gravelMat);
            mesh.scale.set(trap.rx, trap.rz, 1);
            mesh.rotation.x = -Math.PI / 2;
            mesh.rotation.z = trap.rot;
            mesh.position.set(trap.x, -0.04, trap.z);
            this.scene.add(mesh);
        });

        // 3. Silverstone closed spline + inner pit spline
        const vectors = SILVERSTONE_POINTS.map(([x, z]) => new THREE.Vector3(x, 0, z));
        this.trackCurve = new THREE.CatmullRomCurve3(vectors, true, 'centripetal', 0.45);

        const pitVectors = PIT_LANE_POINTS.map(([x, z]) => new THREE.Vector3(x, 0.01, z));
        this.pitCurve = new THREE.CatmullRomCurve3(pitVectors, false, 'centripetal', 0.5);

        const segments = 360;
        const halfWidth = 1.48;

        // Track verge / red-and-white FIA kerb apron
        const kerbTex = this._createKerbTexture();
        const kerbRibbon = this._createTexturedRibbon(this.trackCurve, segments, halfWidth + 0.30, 0.008, 95);
        this.scene.add(new THREE.Mesh(
            kerbRibbon,
            new THREE.MeshStandardMaterial({ map: kerbTex, roughness: 0.85 })
        ));

        // Main procedural grained asphalt ribbon with rubbered racing groove
        const asphaltTex = this._createAsphaltTexture();
        const trackRibbon = this._createTexturedRibbon(this.trackCurve, segments, halfWidth, 0.028, 70);
        this.asphaltMaterial = new THREE.MeshStandardMaterial({
            map: asphaltTex,
            color: 0xffffff,
            roughness: 0.86,
            metalness: 0.06
        });
        this.scene.add(new THREE.Mesh(trackRibbon, this.asphaltMaterial));

        // Crisp white FIA track-limit lines
        this._addEdgeLine(this.trackCurve, segments, halfWidth - 0.08, 0xe8eef5, 0.78);
        this._addEdgeLine(this.trackCurve, segments, -(halfWidth - 0.08), 0xe8eef5, 0.78);

        // Sector-colored thin telemetry centreline (S1 Red, S2 Cyan, S3 Yellow)
        this._addSectorCentreLines(segments);

        // Pit lane asphalt ribbon + pit-wall speed-limit line
        const pitRibbon = this._createTexturedRibbon(this.pitCurve, 64, 0.80, 0.022, 16);
        this.scene.add(new THREE.Mesh(
            pitRibbon,
            new THREE.MeshStandardMaterial({ map: asphaltTex, color: 0xbac4d2, roughness: 0.9 })
        ));
        this.pitLineMaterial = new THREE.LineBasicMaterial({ color: 0xf5c518 });
        const pitLineGeo = new THREE.BufferGeometry().setFromPoints(
            this.pitCurve.getPoints(48).map((p) => new THREE.Vector3(p.x, 0.06, p.z))
        );
        this.scene.add(new THREE.Line(pitLineGeo, this.pitLineMaterial));

        // Realistic Start/Finish line, FIA grid boxes, 5-pod gantry, Main Grandstand, & Pit Wing
        this._addStartFinishComplex();

        // Selection ground ring around active car
        const ringGeo = new THREE.RingGeometry(1.12, 1.38, 32);
        this.selectionRing = new THREE.Mesh(
            ringGeo,
            new THREE.MeshBasicMaterial({ color: 0xffffff, side: THREE.DoubleSide })
        );
        this.selectionRing.rotation.x = -Math.PI / 2;
        this.selectionRing.position.y = 0.09;
        this.selectionRing.visible = false;
        this.scene.add(this.selectionRing);
    }

    _createTurfTexture() {
        const canvas = document.createElement('canvas');
        canvas.width = 512;
        canvas.height = 512;
        const ctx = canvas.getContext('2d');

        // Rich dark British Silverstone lawn base
        ctx.fillStyle = '#183020';
        ctx.fillRect(0, 0, 512, 512);

        // Alternated mown turf strips
        for (let y = 0; y < 512; y += 32) {
            ctx.fillStyle = (y / 32) % 2 === 0 ? '#1d3926' : '#152a1c';
            ctx.fillRect(0, y, 512, 32);
        }

        // Organic sunlit & shaded grass patches for natural field depth
        const patchColors = ['rgba(46, 98, 58, 0.16)', 'rgba(15, 32, 20, 0.22)', 'rgba(58, 108, 62, 0.10)'];
        for (let i = 0; i < 42; i++) {
            const px = (i * 131 + 37) % 512;
            const py = (i * 197 + 61) % 512;
            const rad = 28 + (i % 5) * 16;
            ctx.fillStyle = patchColors[i % patchColors.length];
            ctx.beginPath();
            ctx.arc(px, py, rad, 0, Math.PI * 2);
            ctx.fill();
        }

        // Subtle fine turf grain
        for (let i = 0; i < 4800; i++) {
            const x = (i * 73) % 512;
            const y = (i * 139) % 512;
            ctx.fillStyle = i % 2 === 0 ? 'rgba(180,225,180,0.035)' : 'rgba(0,0,0,0.07)';
            ctx.fillRect(x, y, 2, 2);
        }

        const tex = new THREE.CanvasTexture(canvas);
        tex.wrapS = THREE.RepeatWrapping;
        tex.wrapT = THREE.RepeatWrapping;
        tex.repeat.set(9, 7);
        return tex;
    }

    _createGravelTexture() {
        const canvas = document.createElement('canvas');
        canvas.width = 128;
        canvas.height = 128;
        const ctx = canvas.getContext('2d');
        ctx.fillStyle = '#38332c';
        ctx.fillRect(0, 0, 128, 128);
        for (let i = 0; i < 1400; i++) {
            const x = (i * 53) % 128;
            const y = (i * 97) % 128;
            ctx.fillStyle = i % 3 === 0 ? '#4d463c' : '#2a2621';
            ctx.fillRect(x, y, 2, 2);
        }
        const tex = new THREE.CanvasTexture(canvas);
        tex.wrapS = THREE.RepeatWrapping;
        tex.wrapT = THREE.RepeatWrapping;
        tex.repeat.set(3, 3);
        return tex;
    }

    _createAsphaltTexture() {
        const canvas = document.createElement('canvas');
        canvas.width = 256;
        canvas.height = 256;
        const ctx = canvas.getContext('2d');

        ctx.fillStyle = '#2d333e';
        ctx.fillRect(0, 0, 256, 256);

        const groove = ctx.createLinearGradient(0, 0, 256, 0);
        groove.addColorStop(0.0, 'rgba(12,15,20,0.0)');
        groove.addColorStop(0.32, 'rgba(12,15,20,0.34)');
        groove.addColorStop(0.5, 'rgba(10,12,16,0.44)');
        groove.addColorStop(0.68, 'rgba(12,15,20,0.34)');
        groove.addColorStop(1.0, 'rgba(12,15,20,0.0)');
        ctx.fillStyle = groove;
        ctx.fillRect(0, 0, 256, 256);

        for (let i = 0; i < 3200; i++) {
            const x = (i * 89) % 256;
            const y = (i * 151) % 256;
            ctx.fillStyle = i % 2 === 0 ? 'rgba(255,255,255,0.045)' : 'rgba(0,0,0,0.12)';
            ctx.fillRect(x, y, 1.5, 1.5);
        }

        const tex = new THREE.CanvasTexture(canvas);
        tex.wrapS = THREE.RepeatWrapping;
        tex.wrapT = THREE.RepeatWrapping;
        return tex;
    }

    _createKerbTexture() {
        const canvas = document.createElement('canvas');
        canvas.width = 64;
        canvas.height = 64;
        const ctx = canvas.getContext('2d');
        ctx.fillStyle = '#dde4ec';
        ctx.fillRect(0, 0, 64, 32);
        ctx.fillStyle = '#cc1d1d';
        ctx.fillRect(0, 32, 64, 32);

        const tex = new THREE.CanvasTexture(canvas);
        tex.wrapS = THREE.RepeatWrapping;
        tex.wrapT = THREE.RepeatWrapping;
        return tex;
    }

    _createTexturedRibbon(curve, segments, halfWidth, yHeight, vRepeat) {
        const positions = [];
        const uvs = [];
        const indices = [];
        const up = new THREE.Vector3(0, 1, 0);

        for (let i = 0; i <= segments; i++) {
            const t = i / segments;
            const point = curve.getPointAt(t % 1);
            const tangent = curve.getTangentAt(t % 1).normalize();
            const side = new THREE.Vector3().crossVectors(up, tangent).normalize();

            const left = point.clone().addScaledVector(side, halfWidth);
            const right = point.clone().addScaledVector(side, -halfWidth);
            positions.push(left.x, yHeight, left.z);
            positions.push(right.x, yHeight, right.z);

            const v = t * vRepeat;
            uvs.push(0, v, 1, v);

            if (i < segments) {
                const a = i * 2;
                const b = a + 1;
                const c = a + 2;
                const d = a + 3;
                indices.push(a, b, c, b, d, c);
            }
        }

        const geo = new THREE.BufferGeometry();
        geo.setAttribute('position', new THREE.Float32BufferAttribute(positions, 3));
        geo.setAttribute('uv', new THREE.Float32BufferAttribute(uvs, 2));
        geo.setIndex(indices);
        geo.computeVertexNormals();
        return geo;
    }

    _addEdgeLine(curve, segments, offset, colorHex, opacity) {
        const up = new THREE.Vector3(0, 1, 0);
        const pts = [];
        for (let i = 0; i <= segments; i++) {
            const t = i / segments;
            const p = curve.getPointAt(t % 1);
            const tan = curve.getTangentAt(t % 1).normalize();
            const side = new THREE.Vector3().crossVectors(up, tan).normalize();
            const edge = p.clone().addScaledVector(side, offset);
            pts.push(new THREE.Vector3(edge.x, 0.045, edge.z));
        }
        const geo = new THREE.BufferGeometry().setFromPoints(pts);
        const mat = new THREE.LineBasicMaterial({ color: colorHex, transparent: true, opacity });
        this.scene.add(new THREE.Line(geo, mat));
    }

    _addSectorCentreLines(segments) {
        const mats = [
            new THREE.LineBasicMaterial({ color: 0xe10600, transparent: true, opacity: 0.68 }),
            new THREE.LineBasicMaterial({ color: 0x0ea5e9, transparent: true, opacity: 0.68 }),
            new THREE.LineBasicMaterial({ color: 0xf5c518, transparent: true, opacity: 0.68 })
        ];
        [[0.00, 0.30, mats[0]], [0.30, 0.72, mats[1]], [0.72, 1.00, mats[2]]].forEach(([startT, endT, mat]) => {
            const pts = [];
            const steps = Math.round((endT - startT) * segments);
            for (let i = 0; i <= steps; i++) {
                const t = (startT + (endT - startT) * (i / steps)) % 1;
                const p = this.trackCurve.getPointAt(t);
                pts.push(new THREE.Vector3(p.x, 0.052, p.z));
            }
            const geo = new THREE.BufferGeometry().setFromPoints(pts);
            this.scene.add(new THREE.Line(geo, mat));
        });
    }

    _addStartFinishComplex() {
        const startPos = this.trackCurve.getPointAt(0.015);
        const tangent = this.trackCurve.getTangentAt(0.015).normalize();
        const angle = Math.atan2(tangent.x, tangent.z);

        const complex = new THREE.Group();
        complex.position.set(startPos.x, 0, startPos.z);
        complex.rotation.y = angle;

        // 1. Realistic checkered finish strip + solid white FIA timing line
        const checkerCanvas = document.createElement('canvas');
        checkerCanvas.width = 128;
        checkerCanvas.height = 32;
        const cctx = checkerCanvas.getContext('2d');
        cctx.fillStyle = '#f8fafc';
        cctx.fillRect(0, 0, 128, 5);
        for (let x = 0; x < 16; x++) {
            for (let y = 0; y < 3; y++) {
                cctx.fillStyle = (x + y) % 2 === 0 ? '#f1f5f9' : '#12161e';
                cctx.fillRect(x * 8, 6 + y * 8, 8, 8);
            }
        }
        const checkerTex = new THREE.CanvasTexture(checkerCanvas);
        checkerTex.magFilter = THREE.NearestFilter;

        const finishStrip = new THREE.Mesh(
            new THREE.PlaneGeometry(2.85, 0.92),
            new THREE.MeshBasicMaterial({ map: checkerTex })
        );
        finishStrip.rotation.x = -Math.PI / 2;
        finishStrip.position.set(0, 0.058, 0);
        complex.add(finishStrip);

        // 2. Staggered white F1 starting grid brackets behind start/finish line
        const gridLineMat = new THREE.MeshBasicMaterial({ color: 0xe2e8f0, transparent: true, opacity: 0.78 });
        for (let slot = 0; slot < 6; slot++) {
            const xOff = slot % 2 === 0 ? -0.62 : 0.62;
            const zOff = -1.6 - slot * 1.05;
            const frontBar = new THREE.Mesh(new THREE.PlaneGeometry(0.74, 0.09), gridLineMat);
            frontBar.rotation.x = -Math.PI / 2;
            frontBar.position.set(xOff, 0.056, zOff);
            complex.add(frontBar);

            const leftTick = new THREE.Mesh(new THREE.PlaneGeometry(0.08, 0.34), gridLineMat);
            leftTick.rotation.x = -Math.PI / 2;
            leftTick.position.set(xOff - 0.34, 0.056, zOff - 0.16);
            complex.add(leftTick);

            const rightTick = new THREE.Mesh(new THREE.PlaneGeometry(0.08, 0.34), gridLineMat);
            rightTick.rotation.x = -Math.PI / 2;
            rightTick.position.set(xOff + 0.34, 0.056, zOff - 0.16);
            complex.add(rightTick);
        }

        // 3. Overhead Start Gantry with 5 FIA LED start-light pods
        const steelMat = new THREE.MeshStandardMaterial({ color: 0x4b576b, roughness: 0.5, metalness: 0.5 });
        const darkFrameMat = new THREE.MeshStandardMaterial({ color: 0x151b26, roughness: 0.6 });
        const pillarGeo = new THREE.BoxGeometry(0.20, 2.55, 0.20);

        const leftPillar = new THREE.Mesh(pillarGeo, steelMat);
        leftPillar.position.set(-2.05, 1.28, 0);
        const rightPillar = new THREE.Mesh(pillarGeo, steelMat);
        rightPillar.position.set(2.05, 1.28, 0);

        const truss = new THREE.Mesh(new THREE.BoxGeometry(4.35, 0.42, 0.36), darkFrameMat);
        truss.position.set(0, 2.48, 0);

        this.gantryStatusMat = new THREE.MeshBasicMaterial({ color: 0x3fb950 });
        for (let pod = -2; pod <= 2; pod++) {
            const housing = new THREE.Mesh(new THREE.BoxGeometry(0.32, 0.46, 0.24), darkFrameMat);
            housing.position.set(pod * 0.62, 2.02, 0.16);
            complex.add(housing);

            const led = new THREE.Mesh(new THREE.BoxGeometry(0.20, 0.14, 0.27), this.gantryStatusMat);
            led.position.set(pod * 0.62, 2.00, 0.17);
            complex.add(led);
        }
        complex.add(leftPillar, rightPillar, truss);

        // 4. Main Grandstand on the outer (northeast / -x local) side of Hamilton Straight
        const grandstand = this._buildGrandstand(11.5, 2.6, 4);
        grandstand.position.set(-4.6, 0, -0.8);
        grandstand.rotation.y = Math.PI / 2;
        complex.add(grandstand);

        // 5. Silverstone Wing Pit Garages on the inner (southwest / +x local) side of pit lane
        const pitBuilding = this._buildPitWingBuilding(10.5);
        pitBuilding.position.set(5.4, 0, 0.4);
        pitBuilding.rotation.y = -Math.PI / 2;
        complex.add(pitBuilding);

        this.scene.add(complex);
    }

    _buildGrandstand(length, depth, tiers) {
        const stand = new THREE.Group();
        const concreteMat = new THREE.MeshStandardMaterial({ color: 0x2a3240, roughness: 0.85 });
        const seatMat = new THREE.MeshStandardMaterial({ color: 0x3c4b62, roughness: 0.7 });
        const roofMat = new THREE.MeshStandardMaterial({ color: 0x1c2330, roughness: 0.45, metalness: 0.4 });
        const trimMat = new THREE.MeshBasicMaterial({ color: 0xe10600 });

        // Base plinth
        const base = new THREE.Mesh(new THREE.BoxGeometry(length, 0.45, depth), concreteMat);
        base.position.set(0, 0.22, 0);
        stand.add(base);

        // Stepped seating tiers facing the track (+z local)
        for (let i = 0; i < tiers; i++) {
            const tierHeight = 0.34;
            const tierDepth = depth / tiers;
            const step = new THREE.Mesh(
                new THREE.BoxGeometry(length - 0.2, tierHeight, tierDepth),
                i % 2 === 0 ? seatMat : concreteMat
            );
            step.position.set(0, 0.50 + i * 0.32, (depth / 2) - tierDepth * (i + 0.5));
            stand.add(step);
        }

        // Cantilevered canopy roof + subtle red Silverstone fascia
        const roof = new THREE.Mesh(new THREE.BoxGeometry(length + 0.3, 0.16, depth + 0.6), roofMat);
        roof.position.set(0, 2.45, 0.15);
        roof.rotation.x = 0.08;
        stand.add(roof);

        const fascia = new THREE.Mesh(new THREE.BoxGeometry(length + 0.32, 0.08, 0.08), trimMat);
        fascia.position.set(0, 2.34, depth / 2 + 0.45);
        stand.add(fascia);

        // Rear support columns
        for (let i = -2; i <= 2; i++) {
            const col = new THREE.Mesh(new THREE.BoxGeometry(0.16, 2.45, 0.16), concreteMat);
            col.position.set(i * (length / 4.6), 1.22, -depth / 2 + 0.12);
            stand.add(col);
        }

        return stand;
    }

    _buildPitWingBuilding(length) {
        const wing = new THREE.Group();
        const wallMat = new THREE.MeshStandardMaterial({ color: 0x202734, roughness: 0.65, metalness: 0.25 });
        const roofMat = new THREE.MeshStandardMaterial({ color: 0x2e3748, roughness: 0.4, metalness: 0.5 });
        const bayMat = new THREE.MeshBasicMaterial({ color: 0x3b485e });

        const body = new THREE.Mesh(new THREE.BoxGeometry(length, 1.35, 2.1), wallMat);
        body.position.set(0, 0.68, 0);
        wing.add(body);

        // Iconic sloped Silverstone Wing roof overhang
        const roof = new THREE.Mesh(new THREE.BoxGeometry(length + 0.8, 0.18, 2.8), roofMat);
        roof.position.set(0, 1.46, 0.22);
        roof.rotation.x = -0.06;
        wing.add(roof);

        // Garage bay doors facing pit lane (+z local)
        for (let i = -3; i <= 3; i++) {
            const bay = new THREE.Mesh(new THREE.PlaneGeometry(1.05, 0.62), bayMat);
            bay.position.set(i * 1.38, 0.36, 1.07);
            wing.add(bay);
        }

        return wing;
    }

    _buildOverlayLayer() {
        this.overlay = document.createElement('div');
        this.overlay.className = 'track-label-overlay';
        this.host.appendChild(this.overlay);

        CORNER_LANDMARKS.forEach((lm) => {
            const tag = document.createElement('div');
            tag.className = 'corner-label';
            tag.textContent = lm.name;
            this.overlay.appendChild(tag);
            this.landmarkEls.push({ el: tag, worldPos: new THREE.Vector3(...lm.pos) });
        });
    }

    _createCarMesh(carId, index) {
        const group = new THREE.Group();
        group.userData.carId = carId;

        const livery = CAR_LIVERY_COLORS[index % CAR_LIVERY_COLORS.length];
        const liveryMat = new THREE.MeshStandardMaterial({ color: livery, roughness: 0.32, metalness: 0.45 });
        const carbonMat = new THREE.MeshStandardMaterial({ color: 0x181d26, roughness: 0.55 });
        const tyreMat = new THREE.MeshStandardMaterial({ color: 0x111318, roughness: 0.85 });

        const chassis = new THREE.Mesh(new THREE.BoxGeometry(0.62, 0.24, 1.55), liveryMat);
        chassis.position.set(0, 0.24, -0.05);
        chassis.userData.carId = carId;
        group.add(chassis);

        const sidepods = new THREE.Mesh(new THREE.BoxGeometry(0.92, 0.20, 0.82), liveryMat);
        sidepods.position.set(0, 0.22, -0.15);
        sidepods.userData.carId = carId;
        group.add(sidepods);

        const nose = new THREE.Mesh(new THREE.BoxGeometry(0.32, 0.14, 0.72), liveryMat);
        nose.position.set(0, 0.19, 0.96);
        nose.userData.carId = carId;
        group.add(nose);

        const cockpit = new THREE.Mesh(new THREE.BoxGeometry(0.34, 0.22, 0.52), carbonMat);
        cockpit.position.set(0, 0.38, -0.05);
        cockpit.userData.carId = carId;
        group.add(cockpit);

        const frontWing = new THREE.Mesh(new THREE.BoxGeometry(1.16, 0.06, 0.28), carbonMat);
        frontWing.position.set(0, 0.12, 1.24);
        frontWing.userData.carId = carId;
        group.add(frontWing);

        const rearWing = new THREE.Mesh(new THREE.BoxGeometry(0.96, 0.26, 0.20), carbonMat);
        rearWing.position.set(0, 0.42, -0.92);
        rearWing.userData.carId = carId;
        group.add(rearWing);

        const compoundMat = new THREE.MeshBasicMaterial({ color: COMPOUND_COLORS.MEDIUM });
        [[-0.56, 0.18, 0.78], [0.56, 0.18, 0.78], [-0.58, 0.19, -0.66], [0.58, 0.19, -0.66]].forEach(([wx, wy, wz]) => {
            const tyre = new THREE.Mesh(new THREE.CylinderGeometry(0.18, 0.18, 0.24, 14), tyreMat);
            tyre.rotation.z = Math.PI / 2;
            tyre.position.set(wx, wy, wz);
            tyre.userData.carId = carId;
            group.add(tyre);

            const rim = new THREE.Mesh(new THREE.CylinderGeometry(0.11, 0.11, 0.255, 12), compoundMat);
            rim.rotation.z = Math.PI / 2;
            rim.position.set(wx, wy, wz);
            rim.userData.carId = carId;
            group.add(rim);
        });

        const hitbox = new THREE.Mesh(
            new THREE.BoxGeometry(2.6, 1.5, 3.2),
            new THREE.MeshBasicMaterial({ visible: false })
        );
        hitbox.position.y = 0.5;
        hitbox.userData.carId = carId;
        group.add(hitbox);

        group.userData.compoundMaterial = compoundMat;
        this.scene.add(group);
        return group;
    }

    _ensureCarLabel(car) {
        let el = this.carLabels.get(car.carId);
        if (!el) {
            el = document.createElement('button');
            el.type = 'button';
            el.className = 'car-float-label';
            // pointerdown guarantees immediate selection even while the car moves at 60fps
            el.addEventListener('pointerdown', (e) => {
                e.preventDefault();
                e.stopPropagation();
                if (this.onCarSelected) this.onCarSelected(car.carId);
            });
            this.overlay.appendChild(el);
            this.carLabels.set(car.carId, el);
        }
        const compound = (car.telemetry && car.telemetry['tire.compound']) || 'MEDIUM';
        const dotColor = COMPOUND_CSS[compound] || COMPOUND_CSS.MEDIUM;
        const hasVeto = Boolean(car.latestReport?.activeVetoes?.length);
        el.classList.toggle('selected', car.carId === this.selectedCarId);
        el.classList.toggle('veto', hasVeto);

        const sig = `${car.driverCode}|${compound}`;
        if (el.dataset.sig !== sig) {
            el.dataset.sig = sig;
            el.innerHTML = `<span class="float-dot" style="background:${dotColor}"></span>${car.driverCode}`;
        }
    }

    setCameraMode(mode) {
        this.cameraMode = mode;
        if (mode === 'top') {
            this.camera.position.set(0, 74, 0.1);
            this.camera.lookAt(0, 0, -1);
        } else {
            this.camera.position.set(0, 44, 48);
            this.camera.lookAt(0, 0, -1);
        }
    }

    setSelectedCar(carId) {
        this.selectedCarId = carId;
        for (const [id, el] of this.carLabels.entries()) {
            el.classList.toggle('selected', id === carId);
        }
    }

    resize() {
        if (!this.host) return;
        const w = Math.max(300, this.host.clientWidth);
        const h = Math.max(240, this.host.clientHeight);
        this.camera.aspect = w / h;
        this.camera.updateProjectionMatrix();
        this.renderer.setSize(w, h);
    }

    updateFrame(frame) {
        if (!frame) return;
        const now = performance.now();
        this.isPaused = Boolean(frame.paused);
        this.simSpeedMultiplier = Number(frame.speedMultiplier || 1.0);

        const status = frame.trackStatus;
        if (status) {
            this.currentFlag = status.flag;
            this.currentWetness = Number(status.wetness || 0);

            const flagHex = status.flag === 'RED' ? 0xe10600
                : (status.flag === 'SC' || status.flag === 'VSC') ? 0xf5c518
                : 0x3fb950;
            this.gantryStatusMat.color.setHex(flagHex);
            this.pitLineMaterial.color.setHex(status.pitOpen ? 0xf5c518 : 0xe10600);

            if (status.wetness >= 30) {
                this.asphaltMaterial.color.setHex(0x8899ad);
                this.asphaltMaterial.roughness = 0.28;
                this.asphaltMaterial.metalness = 0.22;
            } else {
                this.asphaltMaterial.color.setHex(0xffffff);
                this.asphaltMaterial.roughness = 0.86;
                this.asphaltMaterial.metalness = 0.06;
            }
        }

        const cars = frame.cars || [];
        const activeIds = new Set(cars.map((c) => c.carId));

        for (const [id, mesh] of this.carMeshes.entries()) {
            if (!activeIds.has(id)) {
                this.scene.remove(mesh);
                this.carMeshes.delete(id);
                this.carMotion.delete(id);
                const lbl = this.carLabels.get(id);
                if (lbl) lbl.remove();
                this.carLabels.delete(id);
            }
        }

        cars.forEach((car, index) => {
            let mesh = this.carMeshes.get(car.carId);
            if (!mesh) {
                mesh = this._createCarMesh(car.carId, index);
                this.carMeshes.set(car.carId, mesh);
            }
            this._ensureCarLabel(car);

            const compound = (car.telemetry && car.telemetry['tire.compound']) || 'MEDIUM';
            mesh.userData.compoundMaterial.color.setHex(COMPOUND_COLORS[compound] ?? COMPOUND_COLORS.MEDIUM);

            const wear = Number(car.telemetry?.['tire.wear'] || 0);
            const finished = Number(car.telemetry?.['race.laps_left'] ?? 1) <= 0;
            const nominalSpeed = this._computeNominalSpeed(wear, finished);

            const prev = this.carMotion.get(car.carId);
            if (!prev) {
                this.carMotion.set(car.carId, {
                    lap: car.lap,
                    serverProgress: car.trackProgress,
                    visualProgress: car.trackProgress,
                    speedPerSec: nominalSpeed,
                    lastUpdateMs: now,
                    inPit: Boolean(car.inPit),
                    pitProgress: 0.0,
                    laneOffset: ((index % 3) - 1) * 0.36
                });
            } else {
                const exitedPit = prev.inPit && !car.inPit;
                const raceReset = car.lap < prev.lap;
                prev.lap = car.lap;
                prev.serverProgress = car.trackProgress;
                prev.speedPerSec = nominalSpeed;
                prev.lastUpdateMs = now;
                if (car.inPit && !prev.inPit) {
                    prev.pitProgress = 0.0;
                }
                if (exitedPit || raceReset) {
                    prev.visualProgress = car.trackProgress;
                }
                prev.inPit = Boolean(car.inPit);
            }
        });
    }

    _computeNominalSpeed(wearPct, finished = false) {
        if (this.isPaused || this.currentFlag === 'RED' || finished) {
            return 0.0;
        }
        // Matches SilverstoneTelemetrySimulator: 0.006 per 100ms tick = 0.060 laps/sec at 1x
        let mult = 1.0;
        if (this.currentFlag === 'SC' || this.currentFlag === 'VSC') mult *= 0.55;
        if (this.currentWetness >= 30.0) mult *= 0.88;
        mult *= Math.max(0.25, 1.0 - (wearPct / 100.0) * 0.10);
        return 0.060 * mult * this.simSpeedMultiplier;
    }

    _bindEvents() {
        window.addEventListener('resize', () => this.resize());

        this.renderer.domElement.addEventListener('pointerdown', (event) => {
            const rect = this.renderer.domElement.getBoundingClientRect();
            this.pointer.x = ((event.clientX - rect.left) / rect.width) * 2 - 1;
            this.pointer.y = -((event.clientY - rect.top) / rect.height) * 2 + 1;
            this.raycaster.setFromCamera(this.pointer, this.camera);

            const hits = this.raycaster.intersectObjects(Array.from(this.carMeshes.values()), true);
            if (hits.length > 0) {
                const carId = hits[0].object.userData.carId;
                if (carId && this.onCarSelected) {
                    this.onCarSelected(carId);
                }
            }
        });
    }

    _projectToOverlay(worldPos, element, yOffsetPx = 0) {
        const projected = worldPos.clone().project(this.camera);
        if (projected.z > 1) {
            element.style.display = 'none';
            return;
        }
        const w = this.host.clientWidth;
        const h = this.host.clientHeight;
        const x = (projected.x * 0.5 + 0.5) * w;
        const y = (-projected.y * 0.5 + 0.5) * h + yOffsetPx;
        element.style.display = 'inline-flex';
        element.style.transform = `translate(-50%, -50%) translate(${x.toFixed(1)}px, ${y.toFixed(1)}px)`;
    }

    _animate() {
        requestAnimationFrame(() => this._animate());

        const now = performance.now();
        const dt = Math.min(0.05, Math.max(0.001, (now - this.lastAnimTime) / 1000));
        this.lastAnimTime = now;

        const up = new THREE.Vector3(0, 1, 0);
        let selectedPos = null;

        for (const [carId, motion] of this.carMotion.entries()) {
            const mesh = this.carMeshes.get(carId);
            if (!mesh) continue;

            if (motion.inPit) {
                if (!this.isPaused) {
                    motion.pitProgress = Math.min(1.0, motion.pitProgress + (dt / 4.5) * this.simSpeedMultiplier);
                }
                // 3-phase realistic pit stop: entry (0..0.40) -> pit-box hold (0.40..0.68) -> exit (0.68..1.0)
                let curveT;
                if (motion.pitProgress < 0.40) {
                    curveT = (motion.pitProgress / 0.40) * 0.48;
                } else if (motion.pitProgress < 0.68) {
                    curveT = 0.48;
                } else {
                    curveT = 0.48 + ((motion.pitProgress - 0.68) / 0.32) * 0.52;
                }
                const pos = this.pitCurve.getPointAt(Math.min(1.0, curveT));
                const tan = this.pitCurve.getTangentAt(Math.min(1.0, curveT)).normalize();
                mesh.position.set(pos.x, 0.03, pos.z);
                mesh.rotation.y = Math.atan2(tan.x, tan.z);
            } else {
                // Smooth deterministic velocity advance + gentle drift-correction phase lock
                const elapsed = Math.min(0.35, (now - motion.lastUpdateMs) / 1000);
                const expected = (motion.serverProgress + motion.speedPerSec * elapsed) % 1.0;

                motion.visualProgress = (motion.visualProgress + motion.speedPerSec * dt) % 1.0;

                let phaseErr = expected - motion.visualProgress;
                if (phaseErr < -0.5) phaseErr += 1.0;
                if (phaseErr > 0.5) phaseErr -= 1.0;
                motion.visualProgress = (motion.visualProgress + phaseErr * Math.min(1.0, dt * 4.0) + 1.0) % 1.0;

                const pos = this.trackCurve.getPointAt(motion.visualProgress);
                const tan = this.trackCurve.getTangentAt(motion.visualProgress).normalize();
                const side = new THREE.Vector3().crossVectors(up, tan).normalize();
                pos.addScaledVector(side, motion.laneOffset);
                mesh.position.set(pos.x, 0.03, pos.z);
                mesh.rotation.y = Math.atan2(tan.x, tan.z);
            }

            if (carId === this.selectedCarId) {
                selectedPos = mesh.position;
            }

            const labelEl = this.carLabels.get(carId);
            if (labelEl) {
                this._projectToOverlay(mesh.position, labelEl, -20);
            }
        }

        for (const lm of this.landmarkEls) {
            this._projectToOverlay(lm.worldPos, lm.el, 0);
        }

        if (selectedPos) {
            this.selectionRing.visible = true;
            this.selectionRing.position.set(selectedPos.x, 0.09, selectedPos.z);
        } else {
            this.selectionRing.visible = false;
        }

        this.renderer.render(this.scene, this.camera);
    }
}
