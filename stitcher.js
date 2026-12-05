/**
 * Client-side equirectangular stitcher and demo panorama generator.
 */

export function generateDemoPanorama(width = 2048, height = 1024) {
  const canvas = document.createElement('canvas');
  canvas.width = width;
  canvas.height = height;
  const ctx = canvas.getContext('2d');

  // Sky to ground gradient
  const grad = ctx.createLinearGradient(0, 0, 0, height);
  grad.addColorStop(0.0, '#0b1d3a');
  grad.addColorStop(0.45, '#2b6cb0');
  grad.addColorStop(0.5, '#fbd38d');
  grad.addColorStop(0.51, '#2d3748');
  grad.addColorStop(1.0, '#11161f');
  ctx.fillStyle = grad;
  ctx.fillRect(0, 0, width, height);

  // Subtle equirectangular grid lines
  ctx.strokeStyle = 'rgba(255, 255, 255, 0.14)';
  ctx.lineWidth = 2;
  for (let x = 0; x <= width; x += width / 12) {
    ctx.beginPath();
    ctx.moveTo(x, 0);
    ctx.lineTo(x, height);
    ctx.stroke();
  }
  for (let y = 0; y <= height; y += height / 6) {
    ctx.beginPath();
    ctx.moveTo(0, y);
    ctx.lineTo(width, y);
    ctx.stroke();
  }

  // Horizon silhouettes
  ctx.fillStyle = '#1a202c';
  ctx.beginPath();
  ctx.moveTo(0, height * 0.5);
  for (let x = 0; x <= width; x += 32) {
    const h = Math.sin(x * 0.008) * 35 + Math.cos(x * 0.021) * 20;
    ctx.lineTo(x, height * 0.5 - Math.abs(h));
  }
  ctx.lineTo(width, height * 0.5);
  ctx.closePath();
  ctx.fill();

  // Cardinal compass markers along horizon
  const cardinals = [
    { label: 'N  0°', frac: 0.0 },
    { label: 'E  90°', frac: 0.25 },
    { label: 'S  180°', frac: 0.5 },
    { label: 'W  270°', frac: 0.75 },
  ];
  ctx.font = 'bold 42px sans-serif';
  ctx.textAlign = 'center';
  ctx.textBaseline = 'middle';
  for (const c of cardinals) {
    const x = c.frac * width;
    ctx.fillStyle = 'rgba(73, 255, 131, 0.9)';
    ctx.fillText(c.label, x === 0 ? 90 : x, height * 0.5 - 60);
  }

  // Sun disc
  ctx.fillStyle = 'rgba(255, 230, 150, 0.9)';
  ctx.beginPath();
  ctx.arc(width * 0.18, height * 0.34, 42, 0, Math.PI * 2);
  ctx.fill();

  return canvas.toDataURL('image/jpeg', 0.9);
}

/**
 * Projects captured camera tiles onto an equirectangular canvas.
 * Each tile: { image: HTMLImageElement | HTMLCanvasElement, yawDeg, pitchDeg }
 */
export async function stitchTilesToEquirectangular(tiles, width = 2048, height = 1024) {
  const canvas = document.createElement('canvas');
  canvas.width = width;
  canvas.height = height;
  const ctx = canvas.getContext('2d');

  // Neutral gradient backdrop for any uncaptured gaps
  const bg = ctx.createLinearGradient(0, 0, 0, height);
  bg.addColorStop(0, '#141b26');
  bg.addColorStop(0.5, '#253042');
  bg.addColorStop(1, '#10141b');
  ctx.fillStyle = bg;
  ctx.fillRect(0, 0, width, height);

  const tileW = Math.round(width * 0.22);
  const tileH = Math.round(height * 0.34);

  for (const tile of tiles) {
    const img = await loadImage(tile.dataUrl);

    // Prepare feathered tile offscreen
    const off = document.createElement('canvas');
    off.width = tileW;
    off.height = tileH;
    const octx = off.getContext('2d');
    octx.drawImage(img, 0, 0, tileW, tileH);

    // Radial alpha mask for soft blending between adjacent tiles
    octx.globalCompositeOperation = 'destination-in';
    const rad = octx.createRadialGradient(
      tileW / 2, tileH / 2, tileW * 0.22,
      tileW / 2, tileH / 2, tileW * 0.55
    );
    rad.addColorStop(0, 'rgba(0,0,0,1)');
    rad.addColorStop(1, 'rgba(0,0,0,0)');
    octx.fillStyle = rad;
    octx.fillRect(0, 0, tileW, tileH);

    // Map yaw [-180..180] and pitch [-90..90] to equirectangular coordinates
    const normYaw = ((((tile.yawDeg % 360) + 360) % 360) / 360);
    const cx = normYaw * width;
    const cy = ((90 - tile.pitchDeg) / 180) * height;

    // Draw wrapped across seam if needed
    for (const offsetX of [-width, 0, width]) {
      const dx = cx - tileW / 2 + offsetX;
      const dy = cy - tileH / 2;
      if (dx + tileW >= 0 && dx <= width) {
        ctx.drawImage(off, dx, dy);
      }
    }
  }

  return canvas.toDataURL('image/jpeg', 0.88);
}

function loadImage(src) {
  return new Promise((resolve, reject) => {
    const img = new Image();
    img.onload = () => resolve(img);
    img.onerror = reject;
    img.src = src;
  });
}
