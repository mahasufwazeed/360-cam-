import * as THREE from 'https://unpkg.com/three@0.170.0/build/three.module.js';

/**
 * Interactive 360° Equirectangular Viewer with Spatial Comment Pins.
 */
export class SphereViewer {
  constructor(container, markerLayer, rippleEl, callbacks = {}) {
    this.container = container;
    this.markerLayer = markerLayer;
    this.rippleEl = rippleEl;
    this.callbacks = callbacks;

    this.yaw = 0; // radians
    this.pitch = 0; // radians
    this.fov = 75;
    this.autorotate = false;
    this.gyroEnabled = false;
    this.pinsVisible = true;
    this.pins = [];

    this.isDragging = false;
    this.pointerDownPos = { x: 0, y: 0 };
    this.lastPointer = { x: 0, y: 0 };
    this.longPressTimer = null;

    this._initThree();
    this._bindEvents();
    this._animate();
  }

  _initThree() {
    this.scene = new THREE.Scene();
    const w = this.container.clientWidth || window.innerWidth;
    const h = this.container.clientHeight || window.innerHeight;
    this.camera = new THREE.PerspectiveCamera(this.fov, w / h, 0.1, 1000);
    this.camera.target = new THREE.Vector3(0, 0, 0);

    this.renderer = new THREE.WebGLRenderer({ antialias: true });
    this.renderer.setPixelRatio(Math.min(window.devicePixelRatio, 2));
    this.renderer.setSize(w, h);
    this.container.prepend(this.renderer.domElement);

    const geometry = new THREE.SphereGeometry(500, 64, 40);
    geometry.scale(-1, 1, 1); // Render inside of sphere
    this.material = new THREE.MeshBasicMaterial({ color: 0x11161f });
    this.sphere = new THREE.Mesh(geometry, this.material);
    this.scene.add(this.sphere);

    this.raycaster = new THREE.Raycaster();
  }

  loadPanorama(dataUrl, pins = []) {
    const loader = new THREE.TextureLoader();
    loader.load(dataUrl, (tex) => {
      tex.colorSpace = THREE.SRGBColorSpace;
      this.material.color.setHex(0xffffff);
      this.material.map = tex;
      this.material.needsUpdate = true;
    });
    this.setPins(pins);
  }

  setPins(pins) {
    this.pins = pins || [];
    this.markerLayer.innerHTML = '';
    for (const pin of this.pins) {
      const el = document.createElement('div');
      el.className = 'spatial-pin';
      el.dataset.id = pin.id;
      el.innerHTML = `<div class="pin-dot" title="${this._escape(pin.text)}">💬</div>`;
      el.addEventListener('click', (e) => {
        e.stopPropagation();
        this.callbacks.onPinClick?.(pin);
      });
      this.markerLayer.appendChild(el);
    }
    this._updatePinPositions();
  }

  setAutorotate(enabled) {
    this.autorotate = enabled;
  }

  setPinsVisible(visible) {
    this.pinsVisible = visible;
    this.markerLayer.style.display = visible ? '' : 'none';
  }

  async toggleGyro(enabled) {
    if (enabled && typeof DeviceOrientationEvent !== 'undefined' && typeof DeviceOrientationEvent.requestPermission === 'function') {
      const res = await DeviceOrientationEvent.requestPermission();
      if (res !== 'granted') return false;
    }
    this.gyroEnabled = enabled;
    return this.gyroEnabled;
  }

  resize() {
    const w = this.container.clientWidth;
    const h = this.container.clientHeight;
    if (!w || !h) return;
    this.camera.aspect = w / h;
    this.camera.updateProjectionMatrix();
    this.renderer.setSize(w, h);
  }

  _bindEvents() {
    const dom = this.renderer.domElement;

    dom.addEventListener('pointerdown', (e) => {
      this.isDragging = true;
      this.pointerDownPos = { x: e.clientX, y: e.clientY };
      this.lastPointer = { x: e.clientX, y: e.clientY };
      this._startLongPress(e.clientX, e.clientY);
    });

    window.addEventListener('pointermove', (e) => {
      if (!this.isDragging) return;
      const dx = e.clientX - this.lastPointer.x;
      const dy = e.clientY - this.lastPointer.y;
      if (Math.hypot(e.clientX - this.pointerDownPos.x, e.clientY - this.pointerDownPos.y) > 8) {
        this._cancelLongPress();
      }
      this.yaw -= dx * 0.004;
      this.pitch = THREE.MathUtils.clamp(this.pitch + dy * 0.004, -Math.PI / 2 + 0.05, Math.PI / 2 - 0.05);
      this.lastPointer = { x: e.clientX, y: e.clientY };
    });

    window.addEventListener('pointerup', () => {
      this.isDragging = false;
      this._cancelLongPress();
    });

    dom.addEventListener('dblclick', (e) => {
      this._triggerPinAtScreenPoint(e.clientX, e.clientY);
    });

    dom.addEventListener('wheel', (e) => {
      e.preventDefault();
      this.fov = THREE.MathUtils.clamp(this.fov + e.deltaY * 0.05, 35, 105);
      this.camera.fov = this.fov;
      this.camera.updateProjectionMatrix();
    }, { passive: false });

    window.addEventListener('deviceorientation', (e) => {
      if (!this.gyroEnabled || e.alpha == null) return;
      this.yaw = THREE.MathUtils.degToRad(-e.alpha);
      this.pitch = THREE.MathUtils.clamp(THREE.MathUtils.degToRad((e.beta || 90) - 90), -Math.PI / 2 + 0.05, Math.PI / 2 - 0.05);
    });

    window.addEventListener('resize', () => this.resize());
  }

  _startLongPress(clientX, clientY) {
    this._cancelLongPress();
    const rect = this.container.getBoundingClientRect();
    this.rippleEl.style.left = `${clientX - rect.left}px`;
    this.rippleEl.style.top = `${clientY - rect.top}px`;
    this.rippleEl.classList.remove('active');

    this.longPressTimer = setTimeout(() => {
      this.longPressTimer = null;
      this.rippleEl.classList.add('active');
      this.isDragging = false;
      this._triggerPinAtScreenPoint(clientX, clientY);
    }, 550);
  }

  _cancelLongPress() {
    if (this.longPressTimer) {
      clearTimeout(this.longPressTimer);
      this.longPressTimer = null;
    }
    this.rippleEl.classList.remove('active');
  }

  _triggerPinAtScreenPoint(clientX, clientY) {
    const rect = this.renderer.domElement.getBoundingClientRect();
    const ndc = new THREE.Vector2(
      ((clientX - rect.left) / rect.width) * 2 - 1,
      -((clientY - rect.top) / rect.height) * 2 + 1
    );
    this.raycaster.setFromCamera(ndc, this.camera);
    const hits = this.raycaster.intersectObject(this.sphere);
    if (!hits.length) return;
    const p = hits[0].point.clone().normalize();
    const pitch = Math.asin(THREE.MathUtils.clamp(p.y, -1, 1));
    const yaw = Math.atan2(p.z, p.x);
    this.callbacks.onLongPress?.({ yaw, pitch });
  }

  _updatePinPositions() {
    if (!this.pinsVisible) return;
    const w = this.container.clientWidth;
    const h = this.container.clientHeight;
    if (!w || !h) return;

    const camDir = new THREE.Vector3();
    this.camera.getWorldDirection(camDir);

    for (const pin of this.pins) {
      const el = this.markerLayer.querySelector(`[data-id="${pin.id}"]`);
      if (!el) continue;

      const worldPos = new THREE.Vector3(
        Math.cos(pin.pitch) * Math.cos(pin.yaw),
        Math.sin(pin.pitch),
        Math.cos(pin.pitch) * Math.sin(pin.yaw)
      ).multiplyScalar(480);

      const dir = worldPos.clone().normalize();
      if (dir.dot(camDir) <= 0.05) {
        el.style.display = 'none';
        continue;
      }

      const projected = worldPos.project(this.camera);
      const x = (projected.x * 0.5 + 0.5) * w;
      const y = (-projected.y * 0.5 + 0.5) * h;
      el.style.left = `${x}px`;
      el.style.top = `${y}px`;
      el.style.display = 'block';
    }
  }

  _animate() {
    requestAnimationFrame(() => this._animate());
    if (this.autorotate && !this.isDragging) {
      this.yaw += 0.0025;
    }

    const lookAt = new THREE.Vector3(
      Math.cos(this.pitch) * Math.cos(this.yaw),
      Math.sin(this.pitch),
      Math.cos(this.pitch) * Math.sin(this.yaw)
    );
    this.camera.lookAt(lookAt);
    this.renderer.render(this.scene, this.camera);
    this._updatePinPositions();
  }

  _escape(str) {
    return String(str).replace(/[&<>"']/g, (m) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[m]));
  }
}
