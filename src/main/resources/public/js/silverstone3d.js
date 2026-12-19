/**
 * Three.js 3/4 angled 3D Silverstone Grand Prix circuit renderer with inner pit lane,
 * smooth multi-car animation, compound colour rings, rain surface shading, and click-to-select raycasting.
 */
import * as THREE from 'https://cdn.jsdelivr.net/npm/three@0.170.0/build/three.module.js';

const COMPOUND_COLORS = {
    SOFT: 0xe10600,
    MEDIUM: 0xf5c518,
    HARD: 0xe8edf2,
    INTERMEDIATE: 0x2ea043,
    WET: 0x2f81f7
};

const CAR_LIVERY_COLORS = [
    0x1e5bc6, // VER
    0x00d2be, // HAM
    0xff8000, // NOR
    0xdc0000, // LEC
    0xf59600, // PIA
    0x6cd3bf, // RUS
    0x229971, // ALO
    0xef4444  // SAI
];

/**
 * Closed control points approximating the iconic Silverstone Grand Prix circuit:
 * Hamilton Straight -> Abbey -> Farm -> Village -> Loop -> Aintree -> Wellington ->
 * Brooklands -> Luffield -> Woodcote -> Copse -> Maggotts/Becketts/Chapel ->
 * Hangar Straight -> Stowe -> Vale -> Club.
 */
const SILVERSTONE_POINTS = [
    [-16, 18],  // Start/Finish on Hamilton Straight
    [-4, 19],   // Abbey entry
    [4, 16],    // Farm curve
    [1, 10],    // Village right-hander
    [-3, 12],   // The Loop hairpin
    [0, 5],     // Aintree
    [14, -4],   // Wellington Straight
    [23, -12],  // Brooklands
    [27, -7],   // Luffield sweep
    [24, 1],    // Woodcote
    [18, 12],   // Copse
    [12, 2],    // Maggotts entry
    [8, -5],    // Becketts left
    [3, -10],   // Chapel exit
    [-10, -21], // Hangar Straight mid
    [-24, -22], // Stowe braking
    [-28, -12], // Vale chicane
    [-22, -2],  // Club approach
    [-24, 12]   // Club exit onto Hamilton Straight
];

const PIT_LANE_POINTS = [
    [-21, 13.5],
    [-15, 15.2],
    [-8, 15.6],
    [-3, 16.4]
];

export class SilverstoneTrackView {
    constructor(hostElement, onCarSelected) {
        this.host = hostElement;
        this.onCarSelected = onCarSelected;
        this.carMeshes = new Map();
        this.carTargets = new Map();
        this.selectedCarId = 'CAR-01';
        this.cameraMode = 'iso';

        this.raycaster = new THREE.Raycaster();
        this.pointer = new THREE.Vector2();

        this._initScene();
        this._buildSilverstoneTrack();
        this._bindEvents();
        this._animate();
    }

    _initScene() {
        const width = Math.max(300, this.host.clientWidth);
        const height = Math.max(240, this.host.clientHeight);

        this.scene = new THREE.Scene();
        this.scene.background = new THREE.Color(0x090c11);

        this.camera = new THREE.PerspectiveCamera(40, width / height, 0.5, 300);
        this.setCameraMode('iso');

        this.renderer = new THREE.WebGLRenderer({ antialias: true, powerPreference: 'high-performance' });
        this.renderer.setSize(width, height);
        this.renderer.setPixelRatio(Math.min(window.devicePixelRatio || 1, 2));
        this.host.innerHTML = '';
        this.host.appendChild(this.renderer.domElement);

        // Clean technical studio lighting (no heavy colored neon glows)
        const ambient = new THREE.AmbientLight(0xd8e2f0, 0.72);
        this.scene.add(ambient);

        const keyLight = new THREE.DirectionalLight(0xffffff, 0.95);
        keyLight.position.set(35, 55, 40);
        this.scene.add(keyLight);

        const rimLight = new THREE.DirectionalLight(0x8aa4c4, 0.35);
        rimLight.position.set(-40, 25, -35);
        this.scene.add(rimLight);

        // Subtle engineering floor grid
        const grid = new THREE.GridHelper(110, 44, 0x1a2230, 0x111722);
        grid.position.y = -0.15;
        this.scene.add(grid);
    }

    _buildSilverstoneTrack() {
        const vectors = SILVERSTONE_POINTS.map(([x, z]) => new THREE.Vector3(x, 0, z));
        this.trackCurve = new THREE.CatmullRomCurve3(vectors, true, 'centripetal', 0.5);

        const pitVectors = PIT_LANE_POINTS.map(([x, z]) => new THREE.Vector3(x, 0.02, z));
        this.pitCurve = new THREE.CatmullRomCurve3(pitVectors, false, 'centripetal', 0.5);

        // Track asphalt ribbon built from extruded planar quad strip
        const segments = 260;
        const halfWidth = 1.65;
        const ribbon = this._createTrackRibbon(this.trackCurve, segments, halfWidth, 0.02);
        this.asphaltMaterial = new THREE.MeshStandardMaterial({
            color: 0x222833,
            roughness: 0.85,
            metalness: 0.08
        });
        this.trackMesh = new THREE.Mesh(ribbon, this.asphaltMaterial);
        this.scene.add(this.trackMesh);

        // Outer & inner crisp white boundary lines
        this._addEdgeLine(this.trackCurve, segments, halfWidth + 0.08, 0xc8d2df);
        this._addEdgeLine(this.trackCurve, segments, -(halfWidth + 0.08), 0xc8d2df);

        // Subtle track status perimeter light rail (subtle status color, no bloom)
        this.flagLineMaterial = new THREE.LineBasicMaterial({ color: 0x2ea043 });
        const centerPoints = this.trackCurve.getPoints(segments).map(p => new THREE.Vector3(p.x, 0.05, p.z));
        const centerGeo = new THREE.BufferGeometry().setFromPoints(centerPoints);
        this.scene.add(new THREE.LineLoop(centerGeo, this.flagLineMaterial));

        // Pit lane asphalt ribbon
        const pitRibbon = this._createTrackRibbon(this.pitCurve, 60, 0.85, 0.015);
        this.pitMaterial = new THREE.MeshStandardMaterial({
            color: 0x191f2a,
            roughness: 0.9,
            metalness: 0.05
        });
        this.scene.add(new THREE.Mesh(pitRibbon, this.pitMaterial));

        this.pitLineMaterial = new THREE.LineBasicMaterial({ color: 0xf5c518 });
        const pitLineGeo = new THREE.BufferGeometry().setFromPoints(
            this.pitCurve.getPoints(48).map(p => new THREE.Vector3(p.x, 0.06, p.z))
        );
        this.scene.add(new THREE.Line(pitLineGeo, this.pitLineMaterial));

        // Start/Finish gantry at t = 0
        this._addStartFinishGantry();

        // Selection ring indicator on ground plane
        const ringGeo = new THREE.RingGeometry(1.15, 1.42, 32);
        const ringMat = new THREE.MeshBasicMaterial({
            color: 0xedf1f7,
            side: THREE.DoubleSide
        });
        this.selectionRing = new THREE.Mesh(ringGeo, ringMat);
        this.selectionRing.rotation.x = -Math.PI / 2;
        this.selectionRing.position.y = 0.08;
        this.selectionRing.visible = false;
        this.scene.add(this.selectionRing);
    }

    _createTrackRibbon(curve, segments, halfWidth, yHeight) {
        const positions = [];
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
        geo.setIndex(indices);
        geo.computeVertexNormals();
        return geo;
    }

    _addEdgeLine(curve, segments, offset, colorHex) {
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
        const mat = new THREE.LineBasicMaterial({ color: colorHex, transparent: true, opacity: 0.45 });
        this.scene.add(new THREE.Line(geo, mat));
    }

    _addStartFinishGantry() {
        const startPos = this.trackCurve.getPointAt(0);
        const tangent = this.trackCurve.getTangentAt(0).normalize();
        const angle = Math.atan2(tangent.x, tangent.z);

        const gantry = new THREE.Group();
        const pillarGeo = new THREE.BoxGeometry(0.18, 2.6, 0.18);
        const pillarMat = new THREE.MeshStandardMaterial({ color: 0x455064 });

        const leftPillar = new THREE.Mesh(pillarGeo, pillarMat);
        leftPillar.position.set(-2.1, 1.3, 0);
        const rightPillar = new THREE.Mesh(pillarGeo, pillarMat);
        rightPillar.position.set(2.1, 1.3, 0);

        const crossbar = new THREE.Mesh(
            new THREE.BoxGeometry(4.4, 0.35, 0.35),
            new THREE.MeshStandardMaterial({ color: 0x1a212e })
        );
        crossbar.position.set(0, 2.55, 0);

        const redTrim = new THREE.Mesh(
            new THREE.BoxGeometry(4.42, 0.08, 0.37),
            new THREE.MeshBasicMaterial({ color: 0xe10600 })
        );
        redTrim.position.set(0, 2.38, 0);

        gantry.add(leftPillar, rightPillar, crossbar, redTrim);
        gantry.position.set(startPos.x, 0, startPos.z);
        gantry.rotation.y = angle;
        this.scene.add(gantry);
    }

    _createCarMesh(carId, index) {
        const group = new THREE.Group();
        group.userData.carId = carId;

        const livery = CAR_LIVERY_COLORS[index % CAR_LIVERY_COLORS.length];

        // Chassis body
        const body = new THREE.Mesh(
            new THREE.BoxGeometry(0.76, 0.28, 1.85),
            new THREE.MeshStandardMaterial({ color: livery, roughness: 0.35, metalness: 0.45 })
        );
        body.position.y = 0.28;
        body.userData.carId = carId;
        group.add(body);

        // Nose cone
        const nose = new THREE.Mesh(
            new THREE.BoxGeometry(0.42, 0.16, 0.65),
            new THREE.MeshStandardMaterial({ color: livery, roughness: 0.35, metalness: 0.45 })
        );
        nose.position.set(0, 0.22, 1.15);
        nose.userData.carId = carId;
        group.add(nose);

        // Front wing
        const frontWing = new THREE.Mesh(
            new THREE.BoxGeometry(1.12, 0.08, 0.30),
            new THREE.MeshStandardMaterial({ color: 0x1c222d, roughness: 0.5 })
        );
        frontWing.position.set(0, 0.14, 1.38);
        frontWing.userData.carId = carId;
        group.add(frontWing);

        // Rear wing
        const rearWing = new THREE.Mesh(
            new THREE.BoxGeometry(0.95, 0.28, 0.22),
            new THREE.MeshStandardMaterial({ color: 0x1c222d, roughness: 0.5 })
        );
        rearWing.position.set(0, 0.46, -0.92);
        rearWing.userData.carId = carId;
        group.add(rearWing);

        // Compound marker beacon on roll hoop
        const compoundMat = new THREE.MeshBasicMaterial({ color: COMPOUND_COLORS.MEDIUM });
        const beacon = new THREE.Mesh(new THREE.BoxGeometry(0.32, 0.18, 0.42), compoundMat);
        beacon.position.set(0, 0.50, -0.15);
        beacon.userData.carId = carId;
        group.add(beacon);

        // Invisible larger click hitbox for effortless selection
        const hitbox = new THREE.Mesh(
            new THREE.BoxGeometry(2.2, 1.4, 2.8),
            new THREE.MeshBasicMaterial({ visible: false })
        );
        hitbox.position.y = 0.5;
        hitbox.userData.carId = carId;
        group.add(hitbox);

        group.userData.compoundMaterial = compoundMat;
        this.scene.add(group);
        return group;
    }

    setCameraMode(mode) {
        this.cameraMode = mode;
        if (mode === 'top') {
            this.camera.position.set(0, 68, 4);
            this.camera.lookAt(0, 0, -2);
        } else {
            // Crisp 3/4 angled Silverstone broadcast perspective
            this.camera.position.set(-4, 38, 46);
            this.camera.lookAt(0, 0, -2);
        }
    }

    setSelectedCar(carId) {
        this.selectedCarId = carId;
    }

    updateFrame(frame) {
        if (!frame) return;

        // Track status visual cues
        const status = frame.trackStatus;
        if (status) {
            if (status.flag === 'RED') {
                this.flagLineMaterial.color.setHex(0xe10600);
            } else if (status.flag === 'SC' || status.flag === 'VSC') {
                this.flagLineMaterial.color.setHex(0xf5c518);
            } else {
                this.flagLineMaterial.color.setHex(0x2ea043);
            }

            this.pitLineMaterial.color.setHex(status.pitOpen ? 0xf5c518 : 0xe10600);

            // Wet asphalt darkens and gains slight sheen when wetness >= 30%
            if (status.wetness >= 30) {
                this.asphaltMaterial.color.setHex(0x161c26);
                this.asphaltMaterial.roughness = 0.35;
            } else {
                this.asphaltMaterial.color.setHex(0x222833);
                this.asphaltMaterial.roughness = 0.85;
            }
        }

        const cars = frame.cars || [];
        const activeIds = new Set(cars.map(c => c.carId));

        // Remove meshes for cars scaled down
        for (const [id, mesh] of this.carMeshes.entries()) {
            if (!activeIds.has(id)) {
                this.scene.remove(mesh);
                this.carMeshes.delete(id);
                this.carTargets.delete(id);
            }
        }

        cars.forEach((car, index) => {
            let mesh = this.carMeshes.get(car.carId);
            if (!mesh) {
                mesh = this._createCarMesh(car.carId, index);
                this.carMeshes.set(car.carId, mesh);
            }

            const compound = (car.telemetry && car.telemetry['tire.compound']) || 'MEDIUM';
            const compoundHex = COMPOUND_COLORS[compound] ?? COMPOUND_COLORS.MEDIUM;
            mesh.userData.compoundMaterial.color.setHex(compoundHex);

            const prev = this.carTargets.get(car.carId);
            const currentVisual = prev ? prev.visualProgress : car.trackProgress;
            this.carTargets.set(car.carId, {
                targetProgress: car.trackProgress,
                visualProgress: currentVisual,
                inPit: Boolean(car.inPit),
                laneOffset: ((index % 3) - 1) * 0.42
            });
        });
    }

    _bindEvents() {
        this._onResize = () => {
            if (!this.host) return;
            const w = Math.max(300, this.host.clientWidth);
            const h = Math.max(240, this.host.clientHeight);
            this.camera.aspect = w / h;
            this.camera.updateProjectionMatrix();
            this.renderer.setSize(w, h);
        };
        window.addEventListener('resize', this._onResize);

        this.renderer.domElement.addEventListener('click', (event) => {
            const rect = this.renderer.domElement.getBoundingClientRect();
            this.pointer.x = ((event.clientX - rect.left) / rect.width) * 2 - 1;
            this.pointer.y = -((event.clientY - rect.top) / rect.height) * 2 + 1;
            this.raycaster.setFromCamera(this.pointer, this.camera);

            const meshes = Array.from(this.carMeshes.values());
            const hits = this.raycaster.intersectObjects(meshes, true);
            if (hits.length > 0) {
                const carId = hits[0].object.userData.carId;
                if (carId && this.onCarSelected) {
                    this.onCarSelected(carId);
                }
            }
        });
    }

    _animate() {
        requestAnimationFrame(() => this._animate());

        const up = new THREE.Vector3(0, 1, 0);
        let selectedPos = null;

        for (const [carId, state] of this.carTargets.entries()) {
            const mesh = this.carMeshes.get(carId);
            if (!mesh) continue;

            // Smooth wrap-around interpolation on [0, 1)
            let diff = state.targetProgress - state.visualProgress;
            if (diff < -0.5) diff += 1.0;
            if (diff > 0.5) diff -= 1.0;
            state.visualProgress = (state.visualProgress + diff * 0.16 + 1.0) % 1.0;

            if (state.inPit) {
                const pitT = 0.5;
                const pos = this.pitCurve.getPointAt(pitT);
                const tan = this.pitCurve.getTangentAt(pitT).normalize();
                mesh.position.set(pos.x, 0.03, pos.z);
                mesh.rotation.y = Math.atan2(tan.x, tan.z);
            } else {
                const pos = this.trackCurve.getPointAt(state.visualProgress);
                const tan = this.trackCurve.getTangentAt(state.visualProgress).normalize();
                const side = new THREE.Vector3().crossVectors(up, tan).normalize();
                pos.addScaledVector(side, state.laneOffset);
                mesh.position.set(pos.x, 0.03, pos.z);
                mesh.rotation.y = Math.atan2(tan.x, tan.z);
            }

            if (carId === this.selectedCarId) {
                selectedPos = mesh.position;
            }
        }

        if (selectedPos) {
            this.selectionRing.visible = true;
            this.selectionRing.position.set(selectedPos.x, 0.08, selectedPos.z);
        } else {
            this.selectionRing.visible = false;
        }

        this.renderer.render(this.scene, this.camera);
    }
}
