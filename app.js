import { generateDemoPanorama, stitchTilesToEquirectangular } from './stitcher.js';
import { SphereViewer } from './viewer.js';

const STORAGE_KEY = 'photo360_full_items_v1';
const USER_KEY = 'photo360_full_user_v1';
const HOLD_MS = 600;

function createTargets() {
  const targets = [];
  for (let i = 0; i < 8; i++) targets.push({ id: `h-${i}`, yawDeg: i * 45, pitchDeg: 0, captured: false });
  for (let i = 0; i < 4; i++) targets.push({ id: `u-${i}`, yawDeg: i * 90 + 22, pitchDeg: 40, captured: false });
  targets.push({ id: 'sky', yawDeg: 0, pitchDeg: 75, captured: false });
  targets.push({ id: 'floor', yawDeg: 0, pitchDeg: -65, captured: false });
  return targets;
}

const SAMPLE_SHOWCASE = [
  {
    id: 'sample-sf',
    title: 'Golden Gate Overlook (Sample)',
    createdAt: 'Showcase',
    location: { name: 'San Francisco, CA', lat: 37.8199, lon: -122.4783 },
    unlocked: true,
    isShowcase: true,
    dataUrl: null, // lazy generated
    pins: [{ id: 'p-sf-1', yaw: 0.3, pitch: 0.05, text: 'Bay view looking east', replies: [] }],
  },
  {
    id: 'sample-tokyo',
    title: 'Shibuya Sky Deck (Sample)',
    createdAt: 'Showcase',
    location: { name: 'Tokyo, Japan', lat: 35.6580, lon: 139.7016 },
    unlocked: true,
    isShowcase: true,
    dataUrl: null,
    pins: [{ id: 'p-tk-1', yaw: -1.1, pitch: -0.1, text: 'Crossing below', replies: [{ text: 'Amazing at sunset!' }] }],
  },
];

function loadUser() {
  try {
    return JSON.parse(localStorage.getItem(USER_KEY) || 'null') || {
      name: 'Guest User',
      signedIn: false,
      unlocksLeft: 2,
      isPro: false,
      seenGuide: false,
    };
  } catch {
    return { name: 'Guest User', signedIn: false, unlocksLeft: 2, isPro: false, seenGuide: false };
  }
}

function loadItems() {
  try {
    return JSON.parse(localStorage.getItem(STORAGE_KEY) || '[]');
  } catch {
    return [];
  }
}

const state = {
  activeView: 'capture',
  yawDeg: 0,
  pitchDeg: 0,
  gyroCaptureEnabled: false,
  hasCamera: false,
  targets: createTargets(),
  capturedTiles: [],
  holdTargetId: null,
  holdStartTs: 0,
  pendingStitchedUrl: null,
  pendingLocation: null,
  user: loadUser(),
  items: loadItems(),
  activeItemId: null,
  pendingPinCoords: null,
  editingPinId: null,
  map: null,
  mapMarkers: [],
};

// Ensure sample showcase items have a generated demo image
function getShowcaseItems() {
  const demo = generateDemoPanorama(1024, 512);
  const samples = SAMPLE_SHOWCASE.map((s) => ({ ...s, dataUrl: s.dataUrl || demo }));
  const userPub = state.items.filter((i) => i.isShowcase && i.location);
  return [...userPub, ...samples];
}

// DOM Refs
const $ = (id) => document.getElementById(id);
const guideOverlay = $('guide-overlay');
const stitchingOverlay = $('stitching-overlay');
const unlocksPill = $('unlocks-pill');

const views = {
  gallery: $('view-gallery'),
  capture: $('view-capture'),
  explore: $('view-explore'),
  profile: $('view-profile'),
};
const tabBtns = document.querySelectorAll('.tab-btn');

const videoEl = $('camera-video');
const fallbackCanvas = $('fallback-bg');
const overlayCanvas = $('guidance-overlay');
const sensorStatusEl = $('sensor-status');
const progressTextEl = $('capture-progress-text');
const captureTipBanner = $('capture-tip-banner');
const btnEnableGyro = $('btn-enable-gyro');
const btnCaptureTile = $('btn-capture-tile');
const btnStitch = $('btn-stitch');
const btnUndoTile = $('btn-undo-tile');
const btnResetCapture = $('btn-reset-capture');
const btnDemoPano = $('btn-demo-pano');

const viewerScreen = $('viewer-screen');
const viewerContainer = $('viewer-container');
const markerLayer = $('marker-layer');
const rippleEl = $('longpress-ripple');
const viewerWatermark = $('viewer-watermark');
const viewerTitleEl = $('viewer-title');
const viewerLocationPill = $('viewer-location-pill');
const pinTotalCountEl = $('pin-total-count');
const btnAutorotate = $('btn-autorotate');
const btnViewerGyro = $('btn-viewer-gyro');
const btnTogglePins = $('btn-toggle-pins');
const btnUnlockOrDownload = $('btn-unlock-or-download');

// Initialize Three.js Viewer
const viewer = new SphereViewer(viewerContainer, markerLayer, rippleEl, {
  onLongPress: (coords) => {
    if (!state.activeItemId) return;
    openCommentModal({ coords });
  },
  onPinClick: (pin) => openCommentModal({ pin }),
});

// Guide / Splash
if (!state.user.seenGuide) {
  guideOverlay.classList.remove('hidden');
}
$('btn-start-app').addEventListener('click', () => {
  state.user.seenGuide = true;
  persistUser();
  guideOverlay.classList.add('hidden');
});
$('btn-open-guide').addEventListener('click', () => guideOverlay.classList.remove('hidden'));

// Tab Navigation
function switchView(name) {
  state.activeView = name;
  tabBtns.forEach((b) => b.classList.toggle('active', b.dataset.view === name));
  Object.entries(views).forEach(([k, el]) => el.classList.toggle('active', k === name));
  if (name === 'gallery') renderGallery();
  if (name === 'explore') renderExplore();
  if (name === 'profile') renderProfile();
}
tabBtns.forEach((b) => b.addEventListener('click', () => switchView(b.dataset.view)));

// Camera Init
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
    sensorStatusEl.textContent = 'Simulated Preview (Drag or Enable Gyro)';
  }
}

// Capture Drag-to-Aim + Gyro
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
  state.pitchDeg = Math.max(-85, Math.min(85, state.pitchDeg + dy * 0.25));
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
  btnEnableGyro.textContent = state.gyroCaptureEnabled ? 'Gyro: On' : 'Gyro: Off';
});

window.addEventListener('deviceorientation', (e) => {
  if (!state.gyroCaptureEnabled || e.alpha == null) return;
  state.yawDeg = (360 - e.alpha) % 360;
  state.pitchDeg = Math.max(-85, Math.min(85, (e.beta || 90) - 90));
});

// Capture Guidance Loop (with Hold-to-Capture Progress Ring)
function renderCaptureLoop(now) {
  requestAnimationFrame(renderCaptureLoop);
  if (state.activeView !== 'capture' || !viewerScreen.classList.contains('hidden')) return;

  const w = overlayCanvas.clientWidth;
  const h = overlayCanvas.clientHeight;
  if (!w || !h) return;
  if (overlayCanvas.width !== w || overlayCanvas.height !== h) {
    overlayCanvas.width = w;
    overlayCanvas.height = h;
  }

  if (!state.hasCamera) drawSimulatedBackground(w, h);
  captureTipBanner.classList.toggle('hidden', state.pitchDeg > -35);

  const ctx = overlayCanvas.getContext('2d');
  ctx.clearRect(0, 0, w, h);

  const cx = w / 2;
  const cy = h / 2;
  const pxPerDeg = w / 70;

  let alignedTarget = null;
  for (const t of state.targets) {
    const dYaw = ((t.yawDeg - state.yawDeg + 540) % 360) - 180;
    const dPitch = t.pitchDeg - state.pitchDeg;
    if (Math.abs(dYaw) > 65 || Math.abs(dPitch) > 65) continue;

    const x = cx + dYaw * pxPerDeg;
    const y = cy - dPitch * pxPerDeg;
    if (!t.captured && Math.hypot(x - cx, y - cy) < 26) {
      alignedTarget = t;
    }

    ctx.beginPath();
    ctx.arc(x, y, t.captured ? 9 : 13, 0, Math.PI * 2);
    ctx.fillStyle = t.captured ? 'rgba(73, 255, 131, 0.9)' : 'rgba(255, 255, 255, 0.25)';
    ctx.fill();
    ctx.lineWidth = 2;
    ctx.strokeStyle = t.captured ? '#ffffff' : 'rgba(255, 255, 255, 0.85)';
    ctx.stroke();
  }

  // Hold-to-capture progress ring
  let holdFraction = 0;
  if (alignedTarget) {
    if (state.holdTargetId !== alignedTarget.id) {
      state.holdTargetId = alignedTarget.id;
      state.holdStartTs = now;
    }
    holdFraction = Math.min(1, (now - state.holdStartTs) / HOLD_MS);
    if (holdFraction >= 1) {
      state.holdTargetId = null;
      captureCurrentTile(alignedTarget);
    }
  } else {
    state.holdTargetId = null;
  }

  // Center reticle
  ctx.beginPath();
  ctx.arc(cx, cy, 30, 0, Math.PI * 2);
  ctx.lineWidth = 2.5;
  ctx.strokeStyle = alignedTarget ? 'rgba(73, 255, 131, 0.4)' : 'rgba(255, 255, 255, 0.65)';
  ctx.stroke();

  if (holdFraction > 0) {
    ctx.beginPath();
    ctx.arc(cx, cy, 30, -Math.PI / 2, -Math.PI / 2 + holdFraction * Math.PI * 2);
    ctx.lineWidth = 4;
    ctx.strokeStyle = '#49ff83';
    ctx.stroke();
  }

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

  ctx.strokeStyle = 'rgba(73, 255, 131, 0.35)';
  ctx.lineWidth = 2;
  ctx.beginPath();
  ctx.moveTo(0, horizonY);
  ctx.lineTo(w, horizonY);
  ctx.stroke();
}

function captureCurrentTile(explicitTarget = null) {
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

  let matched = explicitTarget;
  if (!matched) {
    let bestDist = Infinity;
    for (const t of state.targets) {
      if (t.captured) continue;
      const d = Math.hypot(((t.yawDeg - state.yawDeg + 540) % 360) - 180, t.pitchDeg - state.pitchDeg);
      if (d < bestDist) { bestDist = d; matched = t; }
    }
    if (bestDist >= 32) matched = null;
  }
  if (matched) matched.captured = true;

  state.capturedTiles.push({
    targetId: matched ? matched.id : null,
    dataUrl: snap.toDataURL('image/jpeg', 0.85),
    yawDeg: state.yawDeg,
    pitchDeg: state.pitchDeg,
  });
  updateCaptureProgress();
}

function updateCaptureProgress() {
  const done = state.targets.filter((t) => t.captured).length;
  progressTextEl.textContent = `${done} / ${state.targets.length} targets (${state.capturedTiles.length} tiles)`;
  btnStitch.disabled = state.capturedTiles.length === 0;
  btnUndoTile.disabled = state.capturedTiles.length === 0;
}

btnCaptureTile.addEventListener('click', () => captureCurrentTile());
btnUndoTile.addEventListener('click', () => {
  const last = state.capturedTiles.pop();
  if (last?.targetId) {
    const t = state.targets.find((x) => x.id === last.targetId);
    if (t) t.captured = false;
  }
  updateCaptureProgress();
});
btnResetCapture.addEventListener('click', () => {
  if (state.capturedTiles.length > 0 && !confirm('Exiting or resetting now will cancel your capture. Continue?')) return;
  state.targets = createTargets();
  state.capturedTiles = [];
  updateCaptureProgress();
});

btnStitch.addEventListener('click', async () => {
  if (!state.capturedTiles.length) return;
  stitchingOverlay.classList.remove('hidden');
  try {
    const dataUrl = await stitchTilesToEquirectangular(state.capturedTiles);
    state.pendingStitchedUrl = dataUrl;
    state.targets = createTargets();
    state.capturedTiles = [];
    updateCaptureProgress();
    openNameModal(`360° Capture ${new Date().toLocaleTimeString()}`);
  } finally {
    stitchingOverlay.classList.add('hidden');
  }
});

btnDemoPano.addEventListener('click', () => {
  state.pendingStitchedUrl = generateDemoPanorama();
  openNameModal(`Demo 360° (${new Date().toLocaleTimeString()})`);
});

// Name & Location Picker Modal (OpenStreetMap Nominatim)
function openNameModal(defaultName) {
  $('photo-name-input').value = defaultName;
  $('location-search-input').value = '';
  $('location-results').classList.add('hidden');
  $('location-results').innerHTML = '';
  state.pendingLocation = null;
  $('selected-location-label').textContent = 'No location selected';
  $('name-modal').classList.remove('hidden');
}

$('btn-search-location').addEventListener('click', async () => {
  const q = $('location-search-input').value.trim();
  if (!q) return;
  const resEl = $('location-results');
  resEl.classList.remove('hidden');
  resEl.innerHTML = '<span class="muted">Searching OpenStreetMap...</span>';
  try {
    const resp = await fetch(`https://nominatim.openstreetmap.org/search?format=json&limit=5&q=${encodeURIComponent(q)}`);
    const data = await resp.json();
    resEl.innerHTML = '';
    if (!data.length) {
      resEl.innerHTML = '<span class="muted">No results found.</span>';
      return;
    }
    for (const place of data) {
      const btn = document.createElement('button');
      btn.className = 'location-result-btn';
      btn.textContent = place.display_name;
      btn.addEventListener('click', () => {
        state.pendingLocation = {
          name: place.display_name.split(',').slice(0, 2).join(','),
          lat: parseFloat(place.lat),
          lon: parseFloat(place.lon),
        };
        $('selected-location-label').textContent = `📍 ${state.pendingLocation.name}`;
        resEl.classList.add('hidden');
      });
      resEl.appendChild(btn);
    }
  } catch {
    resEl.innerHTML = '<span class="muted">Location search unavailable offline.</span>';
  }
});

$('btn-cancel-name').addEventListener('click', () => $('name-modal').classList.add('hidden'));
$('btn-save-name').addEventListener('click', () => {
  const title = $('photo-name-input').value.trim() || 'Untitled 360°';
  const item = {
    id: `pano-${Date.now()}`,
    title,
    createdAt: new Date().toLocaleString(),
    location: state.pendingLocation,
    isShowcase: $('publish-showcase-check').checked,
    unlocked: state.user.isPro,
    dataUrl: state.pendingStitchedUrl,
    pins: [],
  };
  state.items.unshift(item);
  persistItems();
  $('name-modal').classList.add('hidden');
  openViewer(item.id);
});

// Fullscreen Viewer
function getActiveItem() {
  return state.items.find((i) => i.id === state.activeItemId)
    || getShowcaseItems().find((i) => i.id === state.activeItemId);
}

function openViewer(id) {
  state.activeItemId = id;
  const item = getActiveItem();
  if (!item) return;

  viewerTitleEl.textContent = item.title;
  if (item.location) {
    viewerLocationPill.textContent = `📍 ${item.location.name}`;
    viewerLocationPill.classList.remove('hidden');
  } else {
    viewerLocationPill.classList.add('hidden');
  }

  updateWatermarkUI(item);
  pinTotalCountEl.textContent = String((item.pins || []).length);
  viewerScreen.classList.remove('hidden');
  viewer.resize();
  viewer.loadPanorama(item.dataUrl, item.pins || []);
}

function updateWatermarkUI(item) {
  const unlocked = item.unlocked || state.user.isPro;
  viewerWatermark.classList.toggle('hidden', unlocked);
  btnUnlockOrDownload.textContent = unlocked ? 'Download' : 'Unlock';
}

$('btn-close-viewer').addEventListener('click', () => {
  viewerScreen.classList.add('hidden');
  if (state.activeView === 'gallery') renderGallery();
});

let autorotateOn = false;
let pinsVisible = true;
btnAutorotate.addEventListener('click', () => {
  autorotateOn = !autorotateOn;
  viewer.setAutorotate(autorotateOn);
  btnAutorotate.classList.toggle('on', autorotateOn);
});
btnViewerGyro.addEventListener('click', async () => {
  const next = await viewer.toggleGyro(!viewer.gyroEnabled);
  btnViewerGyro.classList.toggle('on', next);
});
btnTogglePins.addEventListener('click', () => {
  pinsVisible = !pinsVisible;
  viewer.setPinsVisible(pinsVisible);
  btnTogglePins.classList.toggle('on', pinsVisible);
});

btnUnlockOrDownload.addEventListener('click', () => {
  const item = getActiveItem();
  if (!item) return;
  if (item.unlocked || state.user.isPro) {
    downloadItem(item);
  } else {
    $('paywall-modal').classList.remove('hidden');
  }
});

function downloadItem(item) {
  const a = document.createElement('a');
  a.href = item.dataUrl;
  a.download = `${item.title.replace(/[^a-z0-9_-]+/gi, '_')}.jpg`;
  a.click();
}

// Paywall / Unlocks
$('btn-close-paywall').addEventListener('click', () => $('paywall-modal').classList.add('hidden'));
$('btn-use-unlock').addEventListener('click', () => {
  const item = getActiveItem();
  if (!item) return;
  if (state.user.unlocksLeft <= 0) {
    alert('No free unlocks remaining. Enable Pro (Demo) to unlock all.');
    return;
  }
  state.user.unlocksLeft -= 1;
  item.unlocked = true;
  persistUser();
  persistItems();
  updateWatermarkUI(item);
  $('paywall-modal').classList.add('hidden');
});
$('btn-enable-pro').addEventListener('click', () => {
  state.user.isPro = true;
  persistUser();
  const item = getActiveItem();
  if (item) updateWatermarkUI(item);
  $('paywall-modal').classList.add('hidden');
  renderProfile();
});

// Spatial Comment Modal + Replies
function openCommentModal({ coords = null, pin = null }) {
  const threadEl = $('comment-thread');
  threadEl.innerHTML = '';
  if (pin) {
    state.editingPinId = pin.id;
    state.pendingPinCoords = { yaw: pin.yaw, pitch: pin.pitch };
    $('comment-modal-title').textContent = 'Spatial Pin Thread';
    threadEl.classList.remove('hidden');

    const rootMsg = document.createElement('div');
    rootMsg.className = 'comment-bubble';
    rootMsg.innerHTML = `<small>Pin</small>${escapeHtml(pin.text)}`;
    threadEl.appendChild(rootMsg);

    for (const r of pin.replies || []) {
      const rEl = document.createElement('div');
      rEl.className = 'comment-bubble';
      rEl.innerHTML = `<small>Reply</small>${escapeHtml(r.text)}`;
      threadEl.appendChild(rEl);
    }

    $('comment-input').value = '';
    $('comment-input').placeholder = 'Add a reply to this spatial pin...';
    $('btn-delete-pin').classList.remove('hidden');
  } else {
    state.editingPinId = null;
    state.pendingPinCoords = coords;
    $('comment-modal-title').textContent = 'Add Spatial Comment';
    threadEl.classList.add('hidden');
    $('comment-input').value = '';
    $('comment-input').placeholder = 'Write a note pinned to this 3D direction...';
    $('btn-delete-pin').classList.add('hidden');
  }
  const c = state.pendingPinCoords;
  $('comment-coords').textContent = `yaw: ${(c.yaw * 180 / Math.PI).toFixed(1)}°, pitch: ${(c.pitch * 180 / Math.PI).toFixed(1)}°`;
  $('comment-modal').classList.remove('hidden');
}

$('btn-cancel-comment').addEventListener('click', () => $('comment-modal').classList.add('hidden'));
$('btn-save-comment').addEventListener('click', () => {
  const text = $('comment-input').value.trim();
  const item = getActiveItem();
  if (!text || !item) return;

  item.pins = item.pins || [];
  if (state.editingPinId) {
    const pin = item.pins.find((p) => p.id === state.editingPinId);
    if (pin) {
      pin.replies = pin.replies || [];
      pin.replies.push({ text });
    }
  } else {
    item.pins.push({
      id: `pin-${Date.now()}`,
      yaw: state.pendingPinCoords.yaw,
      pitch: state.pendingPinCoords.pitch,
      text,
      replies: [],
    });
  }
  persistItems();
  viewer.setPins(item.pins);
  pinTotalCountEl.textContent = String(item.pins.length);
  $('comment-modal').classList.add('hidden');
});

$('btn-delete-pin').addEventListener('click', () => {
  const item = getActiveItem();
  if (!item || !state.editingPinId) return;
  item.pins = (item.pins || []).filter((p) => p.id !== state.editingPinId);
  persistItems();
  viewer.setPins(item.pins);
  pinTotalCountEl.textContent = String(item.pins.length);
  $('comment-modal').classList.add('hidden');
});

// Comments List Drawer (Fly-To)
$('btn-comments-drawer').addEventListener('click', () => {
  const item = getActiveItem();
  const body = $('comments-list-body');
  body.innerHTML = '';
  const pins = item?.pins || [];
  if (!pins.length) {
    body.innerHTML = '<p class="muted">No spatial pins yet. Long-press anywhere on the sphere to add one.</p>';
  } else {
    for (const pin of pins) {
      const btn = document.createElement('button');
      btn.className = 'settings-item';
      btn.innerHTML = `<span>💬 ${escapeHtml(pin.text)}</span><span class="muted">${(pin.replies || []).length} replies →</span>`;
      btn.addEventListener('click', () => {
        $('comments-list-modal').classList.add('hidden');
        viewer.flyTo(pin.yaw, pin.pitch);
      });
      body.appendChild(btn);
    }
  }
  $('comments-list-modal').classList.remove('hidden');
});
$('btn-close-comments-list').addEventListener('click', () => $('comments-list-modal').classList.add('hidden'));

// Photo Actions Sheet
$('btn-viewer-actions').addEventListener('click', () => $('actions-modal').classList.remove('hidden'));
$('btn-close-actions').addEventListener('click', () => $('actions-modal').classList.add('hidden'));

$('act-rename').addEventListener('click', () => {
  const item = getActiveItem();
  if (!item) return;
  const next = prompt('Rename photosphere:', item.title);
  if (next && next.trim()) {
    item.title = next.trim();
    viewerTitleEl.textContent = item.title;
    persistItems();
  }
  $('actions-modal').classList.add('hidden');
});

$('act-maps').addEventListener('click', () => {
  const item = getActiveItem();
  if (!item?.location) {
    alert('No location attached to this photosphere.');
    return;
  }
  window.open(`https://www.google.com/maps/search/?api=1&query=${item.location.lat},${item.location.lon}`, '_blank');
  $('actions-modal').classList.add('hidden');
});

$('act-share').addEventListener('click', async () => {
  const item = getActiveItem();
  if (!item) return;
  if (navigator.share) {
    await navigator.share({ title: item.title, text: `Check out my 360° photo: ${item.title}` }).catch(() => {});
  } else {
    alert(`Share title copied: "${item.title}"`);
  }
  $('actions-modal').classList.add('hidden');
});

$('act-download').addEventListener('click', () => {
  const item = getActiveItem();
  if (!item) return;
  if (!item.unlocked && !state.user.isPro) {
    $('actions-modal').classList.add('hidden');
    $('paywall-modal').classList.remove('hidden');
    return;
  }
  downloadItem(item);
  $('actions-modal').classList.add('hidden');
});

$('act-delete').addEventListener('click', () => {
  if (!confirm('Delete this photosphere?')) return;
  state.items = state.items.filter((i) => i.id !== state.activeItemId);
  persistItems();
  $('actions-modal').classList.add('hidden');
  viewerScreen.classList.add('hidden');
  renderGallery();
});

// Gallery
$('gallery-search').addEventListener('input', renderGallery);
function renderGallery() {
  const grid = $('gallery-grid');
  const q = $('gallery-search').value.trim().toLowerCase();
  const list = state.items.filter((i) => i.title.toLowerCase().includes(q));
  if (!list.length) {
    grid.innerHTML = '<p class="muted">No 360° photos found. Capture one or tap "Demo 360°".</p>';
    return;
  }
  grid.innerHTML = '';
  for (const item of list) {
    const card = document.createElement('div');
    card.className = 'gallery-card';
    card.innerHTML = `
      <img src="${item.dataUrl}" alt="${escapeHtml(item.title)}" />
      <div class="gallery-card-body">
        <div class="gallery-card-title">${escapeHtml(item.title)}</div>
        <div class="gallery-card-meta">${(item.pins || []).length} pins • ${item.unlocked || state.user.isPro ? 'Unlocked' : 'Watermarked'}</div>
      </div>
    `;
    card.addEventListener('click', () => openViewer(item.id));
    grid.appendChild(card);
  }
}

// Explore / Showcase Map (Leaflet)
function renderExplore() {
  const showcase = getShowcaseItems();
  $('explore-count').textContent = `${showcase.length} locations`;

  if (!state.map && typeof L !== 'undefined') {
    state.map = L.map('explore-map').setView([25, 0], 2);
    L.tileLayer('https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png', {
      attribution: '© OpenStreetMap',
    }).addTo(state.map);
  }
  if (state.map) {
    setTimeout(() => state.map.invalidateSize(), 120);
    state.mapMarkers.forEach((m) => m.remove());
    state.mapMarkers = [];
    for (const item of showcase) {
      if (!item.location) continue;
      const m = L.marker([item.location.lat, item.location.lon]).addTo(state.map);
      m.bindPopup(`<b>${escapeHtml(item.title)}</b><br/>${escapeHtml(item.location.name)}`);
      m.on('click', () => openViewer(item.id));
      state.mapMarkers.push(m);
    }
  }

  const listEl = $('explore-list');
  listEl.innerHTML = '';
  for (const item of showcase) {
    const row = document.createElement('div');
    row.className = 'explore-item';
    row.innerHTML = `
      <img src="${item.dataUrl}" alt="" />
      <div>
        <div class="gallery-card-title">${escapeHtml(item.title)}</div>
        <div class="gallery-card-meta">📍 ${escapeHtml(item.location?.name || 'Worldwide')}</div>
      </div>
    `;
    row.addEventListener('click', () => openViewer(item.id));
    listEl.appendChild(row);
  }
}

// Profile & Auth / Feedback
function renderProfile() {
  $('profile-name').textContent = state.user.name;
  $('profile-avatar').textContent = (state.user.name || 'G')[0].toUpperCase();
  $('profile-sub').textContent = state.user.isPro
    ? 'Pro Active • Unlimited Unlocks'
    : state.user.signedIn ? 'Signed in locally' : 'Guest mode • Sign in to unlock features';
  $('btn-auth-toggle').textContent = state.user.signedIn ? 'Sign Out' : 'Sign In';

  const totalPins = state.items.reduce((sum, i) => sum + (i.pins?.length || 0), 0);
  $('stat-captures').textContent = String(state.items.length);
  $('stat-pins').textContent = String(totalPins);
  $('stat-unlocks').textContent = state.user.isPro ? '∞' : String(state.user.unlocksLeft);
  unlocksPill.textContent = state.user.isPro ? 'PRO' : `${state.user.unlocksLeft} Free Unlocks`;
}

$('btn-auth-toggle').addEventListener('click', () => {
  if (state.user.signedIn) {
    state.user.signedIn = false;
    state.user.name = 'Guest User';
    persistUser();
    renderProfile();
  } else {
    $('auth-modal').classList.remove('hidden');
  }
});
$('btn-cancel-auth').addEventListener('click', () => $('auth-modal').classList.add('hidden'));
$('btn-confirm-auth').addEventListener('click', () => {
  const name = $('auth-name-input').value.trim() || 'Creator';
  state.user.signedIn = true;
  state.user.name = name;
  persistUser();
  $('auth-modal').classList.add('hidden');
  renderProfile();
});

$('btn-open-paywall').addEventListener('click', () => $('paywall-modal').classList.remove('hidden'));
$('btn-open-feedback').addEventListener('click', () => $('feedback-modal').classList.remove('hidden'));
$('btn-cancel-feedback').addEventListener('click', () => $('feedback-modal').classList.add('hidden'));
$('btn-send-feedback').addEventListener('click', () => {
  $('feedback-input').value = '';
  $('feedback-modal').classList.add('hidden');
  alert('Feedback saved locally. Thank you!');
});
$('btn-clear-storage').addEventListener('click', () => {
  if (!confirm('Delete all local 360° captures?')) return;
  state.items = [];
  persistItems();
  renderProfile();
});

function persistItems() {
  try { localStorage.setItem(STORAGE_KEY, JSON.stringify(state.items)); } catch {}
}
function persistUser() {
  try { localStorage.setItem(USER_KEY, JSON.stringify(state.user)); } catch {}
  unlocksPill.textContent = state.user.isPro ? 'PRO' : `${state.user.unlocksLeft} Free Unlocks`;
}
function escapeHtml(str) {
  return String(str).replace(/[&<>"']/g, (m) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[m]));
}

// Boot
persistUser();
updateCaptureProgress();
initCamera();
requestAnimationFrame(renderCaptureLoop);
