import { generateDemoPanorama, stitchTilesToEquirectangular } from './stitcher.js';
import { SphereViewer } from './viewer.js';

const STORAGE_KEY = 'photo360_lite_items';

// Target capture dots: 8 horizon + zenith + nadir
function createTargets() {
  const targets = [];
  for (let i = 0; i < 8; i++) {
    targets.push({ id: `h-${i}`, yawDeg: i * 45, pitchDeg: 0, captured: false });
  }
  targets.push({ id: 'top', yawDeg: 0, pitchDeg: 55, captured: false });
  targets.push({ id: 'bottom', yawDeg: 0, pitchDeg: -55, captured: false });
  return targets;
}

const state = {
  activeView: 'capture',
  yawDeg: 0,
  pitchDeg: 0,
  gyroCaptureEnabled: false,
  hasCamera: false,
  targets: createTargets(),
  capturedTiles: [],
  items: loadItems(),
  activeItemId: null,
  pendingPinCoords: null,
  editingPinId: null,
};

// DOM refs
const tabBtns = document.querySelectorAll('.tab-btn');
const views = {
  capture: document.getElementById('view-capture'),
  viewer: document.getElementById('view-viewer'),
  gallery: document.getElementById('view-gallery'),
};

const videoEl = document.getElementById('camera-video');
const fallbackCanvas = document.getElementById('fallback-bg');
const overlayCanvas = document.getElementById('guidance-overlay');
const sensorStatusEl = document.getElementById('sensor-status');
const progressTextEl = document.getElementById('capture-progress-text');
const btnEnableGyro = document.getElementById('btn-enable-gyro');
const btnCaptureTile = document.getElementById('btn-capture-tile');
const btnStitch = document.getElementById('btn-stitch');
const btnResetCapture = document.getElementById('btn-reset-capture');
const btnDemoPano = document.getElementById('btn-demo-pano');

const viewerContainer = document.getElementById('viewer-container');
const markerLayer = document.getElementById('marker-layer');
const rippleEl = document.getElementById('longpress-ripple');
const viewerTitleEl = document.getElementById('viewer-title');
const btnAutorotate = document.getElementById('btn-autorotate');
const btnViewerGyro = document.getElementById('btn-viewer-gyro');
const btnTogglePins = document.getElementById('btn-toggle-pins');
const btnDownloadPano = document.getElementById('btn-download-pano');

const galleryGrid = document.getElementById('gallery-grid');
const galleryCount = document.getElementById('gallery-count');

const commentModal = document.getElementById('comment-modal');
const commentModalTitle = document.getElementById('comment-modal-title');
const commentCoords = document.getElementById('comment-coords');
const commentExisting = document.getElementById('comment-existing');
const commentInput = document.getElementById('comment-input');
const btnDeletePin = document.getElementById('btn-delete-pin');
const btnCancelComment = document.getElementById('btn-cancel-comment');
const btnSaveComment = document.getElementById('btn-save-comment');

// Initialize Three.js Viewer
const viewer = new SphereViewer(viewerContainer, markerLayer, rippleEl, {
  onLongPress: (coords) => {
    if (!state.activeItemId) return;
    openCommentModal({ coords });
  },
  onPinClick: (pin) => {
    openCommentModal({ pin });
  },
});

// Tab navigation
function switchView(name) {
  state.activeView = name;
  tabBtns.forEach((b) => b.classList.toggle('active', b.dataset.view === name));
  Object.entries(views).forEach(([k, el]) => el.classList.toggle('active', k === name));
  if (name === 'viewer') {
    viewer.resize();
  } else if (name === 'gallery') {
    renderGallery();
  }
}

tabBtns.forEach((btn) => btn.addEventListener('click', () => switchView(btn.dataset.view)));

// Camera setup with simulated fallback
async function initCamera() {
  try {
    const stream = await navigator.mediaDevices.getUserMedia({
      video: { facingMode: 'environment', width: { ideal: 1280 }, height: { ideal: 720 } },
      audio: false,
    });
    videoEl.srcObject = stream;
    state.hasCamera = true;
    fallbackCanvas.classList.add('hidden');
  } catch {
    state.hasCamera = false;
    fallbackCanvas.classList.remove('hidden');
    sensorStatusEl.textContent = 'Camera unavailable — Simulated Preview (Drag to aim)';
  }
}

// Drag-to-aim orientation on capture overlay
let dragAim = false;
let lastAim = { x: 0, y: 0 };

overlayCanvas.addEventListener('pointerdown', (e) => {
  dragAim = true;
  lastAim = { x: e.clientX, y: e.clientY };
});
window.addEventListener('pointermove', (e) => {
  if (!dragAim || state.activeView !== 'capture') return;
  const dx = e.clientX - lastAim.x;
  const dy = e.clientY - lastAim.y;
  state.yawDeg = (state.yawDeg - dx * 0.25 + 360) % 360;
  state.pitchDeg = Math.max(-80, Math.min(80, state.pitchDeg + dy * 0.25));
  lastAim = { x: e.clientX, y: e.clientY };
});
window.addEventListener('pointerup', () => { dragAim = false; });

btnEnableGyro.addEventListener('click', async () => {
  if (typeof DeviceOrientationEvent !== 'undefined' && typeof DeviceOrientationEvent.requestPermission === 'function') {
    const res = await DeviceOrientationEvent.requestPermission();
    if (res !== 'granted') return;
  }
  state.gyroCaptureEnabled = !state.gyroCaptureEnabled;
  btnEnableGyro.classList.toggle('on', state.gyroCaptureEnabled);
  btnEnableGyro.textContent = state.gyroCaptureEnabled ? 'Gyro: On' : 'Enable Gyro';
});

window.addEventListener('deviceorientation', (e) => {
  if (!state.gyroCaptureEnabled || e.alpha == null) return;
  state.yawDeg = (360 - e.alpha) % 360;
  state.pitchDeg = Math.max(-85, Math.min(85, (e.beta || 90) - 90));
});

// Capture guidance & fallback render loop
function renderCaptureLoop() {
  requestAnimationFrame(renderCaptureLoop);
  if (state.activeView !== 'capture') return;

  const w = overlayCanvas.clientWidth;
  const h = overlayCanvas.clientHeight;
  if (!w || !h) return;

  if (overlayCanvas.width !== w || overlayCanvas.height !== h) {
    overlayCanvas.width = w;
    overlayCanvas.height = h;
  }

  if (!state.hasCamera) {
    drawSimulatedBackground(w, h);
  }

  const ctx = overlayCanvas.getContext('2d');
  ctx.clearRect(0, 0, w, h);

  const cx = w / 2;
  const cy = h / 2;
  const pxPerDeg = w / 70; // ~70° horizontal FOV

  // Project each target dot relative to current yaw/pitch
  let alignedTarget = null;
  for (const t of state.targets) {
    let dYaw = ((t.yawDeg - state.yawDeg + 540) % 360) - 180;
    const dPitch = t.pitchDeg - state.pitchDeg;
    if (Math.abs(dYaw) > 65 || Math.abs(dPitch) > 65) continue;

    const x = cx + dYaw * pxPerDeg;
    const y = cy - dPitch * pxPerDeg;
    const dist = Math.hypot(x - cx, y - cy);

    if (!t.captured && dist < 28) {
      alignedTarget = t;
    }

    ctx.beginPath();
    ctx.arc(x, y, t.captured ? 10 : 13, 0, Math.PI * 2);
    ctx.fillStyle = t.captured ? 'rgba(73, 255, 131, 0.9)' : 'rgba(255, 255, 255, 0.25)';
    ctx.fill();
    ctx.lineWidth = 2;
    ctx.strokeStyle = t.captured ? '#ffffff' : 'rgba(255, 255, 255, 0.85)';
    ctx.stroke();
  }

  // Center reticle ring
  ctx.beginPath();
  ctx.arc(cx, cy, 28, 0, Math.PI * 2);
  ctx.lineWidth = alignedTarget ? 3 : 2;
  ctx.strokeStyle = alignedTarget ? '#49ff83' : 'rgba(255, 255, 255, 0.75)';
  ctx.stroke();

  if (state.hasCamera) {
    sensorStatusEl.textContent = `Yaw ${Math.round(state.yawDeg)}° • Pitch ${Math.round(state.pitchDeg)}°`;
  }
}

function drawSimulatedBackground(w, h) {
  if (fallbackCanvas.width !== w || fallbackCanvas.height !== h) {
    fallbackCanvas.width = w;
    fallbackCanvas.height = h;
  }
  const ctx = fallbackCanvas.getContext('2d');
  const horizonY = h / 2 + state.pitchDeg * (w / 70);

  const grad = ctx.createLinearGradient(0, 0, 0, h);
  grad.addColorStop(0, '#0f2547');
  grad.addColorStop(0.5, '#1e3a5f');
  grad.addColorStop(1, '#141923');
  ctx.fillStyle = grad;
  ctx.fillRect(0, 0, w, h);

  // Horizon line
  ctx.strokeStyle = 'rgba(73, 255, 131, 0.35)';
  ctx.lineWidth = 2;
  ctx.beginPath();
  ctx.moveTo(0, horizonY);
  ctx.lineTo(w, horizonY);
  ctx.stroke();

  // Vertical azimuth markers every 45°
  const pxPerDeg = w / 70;
  ctx.font = '600 13px sans-serif';
  ctx.fillStyle = 'rgba(255, 255, 255, 0.45)';
  ctx.textAlign = 'center';
  for (let deg = 0; deg < 360; deg += 45) {
    const dYaw = ((deg - state.yawDeg + 540) % 360) - 180;
    if (Math.abs(dYaw) > 60) continue;
    const x = w / 2 + dYaw * pxPerDeg;
    ctx.fillRect(x, horizonY - 12, 1, 24);
    ctx.fillText(`${deg}°`, x, horizonY + 32);
  }
}

function captureCurrentTile() {
  const snap = document.createElement('canvas');
  snap.width = 640;
  snap.height = 480;
  const ctx = snap.getContext('2d');

  if (state.hasCamera && videoEl.readyState >= 2) {
    ctx.drawImage(videoEl, 0, 0, snap.width, snap.height);
  } else {
    ctx.drawImage(fallbackCanvas, 0, 0, snap.width, snap.height);
    ctx.fillStyle = 'rgba(73, 255, 131, 0.85)';
    ctx.font = 'bold 24px sans-serif';
    ctx.fillText(`Tile ${Math.round(state.yawDeg)}° / ${Math.round(state.pitchDeg)}°`, 24, 48);
  }

  // Mark closest uncaptured target as captured if within 25°
  let best = null;
  let bestDist = Infinity;
  for (const t of state.targets) {
    if (t.captured) continue;
    const dYaw = ((t.yawDeg - state.yawDeg + 540) % 360) - 180;
    const dPitch = t.pitchDeg - state.pitchDeg;
    const d = Math.hypot(dYaw, dPitch);
    if (d < bestDist) {
      bestDist = d;
      best = t;
    }
  }
  if (best && bestDist < 30) {
    best.captured = true;
  }

  state.capturedTiles.push({
    dataUrl: snap.toDataURL('image/jpeg', 0.85),
    yawDeg: state.yawDeg,
    pitchDeg: state.pitchDeg,
  });

  updateCaptureProgress();
}

function updateCaptureProgress() {
  const doneCount = state.targets.filter((t) => t.captured).length;
  progressTextEl.textContent = `${doneCount} / ${state.targets.length} targets (${state.capturedTiles.length} tiles)`;
  btnStitch.disabled = state.capturedTiles.length === 0;
}

btnCaptureTile.addEventListener('click', captureCurrentTile);

btnResetCapture.addEventListener('click', () => {
  state.targets = createTargets();
  state.capturedTiles = [];
  updateCaptureProgress();
});

btnStitch.addEventListener('click', async () => {
  if (!state.capturedTiles.length) return;
  btnStitch.disabled = true;
  btnStitch.textContent = 'Stitching...';
  try {
    const dataUrl = await stitchTilesToEquirectangular(state.capturedTiles);
    saveAndOpenPanorama(dataUrl, `Capture ${new Date().toLocaleTimeString()}`);
    state.targets = createTargets();
    state.capturedTiles = [];
    updateCaptureProgress();
  } finally {
    btnStitch.textContent = 'Stitch 360°';
    btnStitch.disabled = state.capturedTiles.length === 0;
  }
});

btnDemoPano.addEventListener('click', () => {
  const dataUrl = generateDemoPanorama();
  saveAndOpenPanorama(dataUrl, `Demo 360° (${new Date().toLocaleTimeString()})`);
});

// Viewer controls
let autorotateOn = false;
let pinsVisible = true;

btnAutorotate.addEventListener('click', () => {
  autorotateOn = !autorotateOn;
  viewer.setAutorotate(autorotateOn);
  btnAutorotate.classList.toggle('on', autorotateOn);
  btnAutorotate.textContent = `Auto-Rotate: ${autorotateOn ? 'On' : 'Off'}`;
});

btnViewerGyro.addEventListener('click', async () => {
  const next = await viewer.toggleGyro(!viewer.gyroEnabled);
  btnViewerGyro.classList.toggle('on', next);
  btnViewerGyro.textContent = `Gyro: ${next ? 'On' : 'Off'}`;
});

btnTogglePins.addEventListener('click', () => {
  pinsVisible = !pinsVisible;
  viewer.setPinsVisible(pinsVisible);
  btnTogglePins.textContent = `Pins: ${pinsVisible ? 'On' : 'Off'}`;
});

btnDownloadPano.addEventListener('click', () => {
  const item = state.items.find((i) => i.id === state.activeItemId);
  if (!item) return;
  const a = document.createElement('a');
  a.href = item.dataUrl;
  a.download = `${item.title.replace(/[^a-z0-9_-]+/gi, '_')}.jpg`;
  a.click();
});

// Spatial Comment Modal
function openCommentModal({ coords = null, pin = null }) {
  if (pin) {
    state.editingPinId = pin.id;
    state.pendingPinCoords = { yaw: pin.yaw, pitch: pin.pitch };
    commentModalTitle.textContent = 'Edit Spatial Pin';
    commentExisting.textContent = pin.text;
    commentExisting.classList.remove('hidden');
    commentInput.value = pin.text;
    btnDeletePin.classList.remove('hidden');
  } else {
    state.editingPinId = null;
    state.pendingPinCoords = coords;
    commentModalTitle.textContent = 'Add Spatial Comment';
    commentExisting.classList.add('hidden');
    commentInput.value = '';
    btnDeletePin.classList.add('hidden');
  }

  const c = state.pendingPinCoords;
  commentCoords.textContent = `yaw: ${(c.yaw * 180 / Math.PI).toFixed(1)}°, pitch: ${(c.pitch * 180 / Math.PI).toFixed(1)}°`;
  commentModal.classList.remove('hidden');
  commentInput.focus();
}

btnCancelComment.addEventListener('click', () => commentModal.classList.add('hidden'));

btnSaveComment.addEventListener('click', () => {
  const text = commentInput.value.trim();
  const item = state.items.find((i) => i.id === state.activeItemId);
  if (!text || !item) return;

  if (state.editingPinId) {
    const pin = item.pins.find((p) => p.id === state.editingPinId);
    if (pin) pin.text = text;
  } else {
    item.pins.push({
      id: `pin-${Date.now()}`,
      yaw: state.pendingPinCoords.yaw,
      pitch: state.pendingPinCoords.pitch,
      text,
    });
  }

  persistItems();
  viewer.setPins(item.pins);
  commentModal.classList.add('hidden');
});

btnDeletePin.addEventListener('click', () => {
  const item = state.items.find((i) => i.id === state.activeItemId);
  if (!item || !state.editingPinId) return;
  item.pins = item.pins.filter((p) => p.id !== state.editingPinId);
  persistItems();
  viewer.setPins(item.pins);
  commentModal.classList.add('hidden');
});

// Persistence & Gallery
function loadItems() {
  try {
    return JSON.parse(localStorage.getItem(STORAGE_KEY) || '[]');
  } catch {
    return [];
  }
}

function persistItems() {
  try {
    localStorage.setItem(STORAGE_KEY, JSON.stringify(state.items));
  } catch {
    // Ignore quota errors on very large images
  }
  galleryCount.textContent = String(state.items.length);
}

function saveAndOpenPanorama(dataUrl, title) {
  const item = {
    id: `pano-${Date.now()}`,
    title,
    createdAt: new Date().toLocaleString(),
    dataUrl,
    pins: [],
  };
  state.items.unshift(item);
  persistItems();
  openPanorama(item.id);
}

function openPanorama(id) {
  const item = state.items.find((i) => i.id === id);
  if (!item) return;
  state.activeItemId = item.id;
  viewerTitleEl.textContent = item.title;
  switchView('viewer');
  viewer.loadPanorama(item.dataUrl, item.pins);
}

function renderGallery() {
  galleryCount.textContent = String(state.items.length);
  if (!state.items.length) {
    galleryGrid.innerHTML = `<p style="color: var(--muted); font-size: 13px;">No saved 360° photos yet. Capture one or click "Generate Demo 360°" on the Capture tab.</p>`;
    return;
  }
  galleryGrid.innerHTML = '';
  for (const item of state.items) {
    const card = document.createElement('div');
    card.className = 'gallery-card';
    card.innerHTML = `
      <img src="${item.dataUrl}" alt="${item.title}" />
      <div class="gallery-card-body">
        <div>
          <div class="gallery-card-title">${item.title}</div>
          <div class="gallery-card-meta">${item.pins.length} spatial pins • ${item.createdAt}</div>
        </div>
      </div>
    `;
    card.addEventListener('click', () => openPanorama(item.id));
    galleryGrid.appendChild(card);
  }
}

// Boot
persistItems();
updateCaptureProgress();
initCamera();
renderCaptureLoop();

if (state.items.length > 0) {
  const first = state.items[0];
  state.activeItemId = first.id;
  viewerTitleEl.textContent = first.title;
  viewer.loadPanorama(first.dataUrl, first.pins);
}
