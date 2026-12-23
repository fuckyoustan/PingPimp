const sprites = new Map();

export function observeVisibility(element, onChange, options = {}) {
  if (!element || typeof IntersectionObserver === 'undefined') {
    onChange(true);
    return () => {};
  }
  const observer = new IntersectionObserver(([entry]) => onChange(entry.isIntersecting), {
    rootMargin: '80px 0px',
    threshold: 0.01,
    ...options,
  });
  observer.observe(element);
  return () => observer.disconnect();
}

export function visibilityLoop(element, onFrame, options) {
  let frame = 0;
  let visible = true;
  const tick = now => {
    frame = 0;
    if (!visible) return;
    onFrame(now);
    if (visible) frame = requestAnimationFrame(tick);
  };
  const start = () => {
    if (!frame) frame = requestAnimationFrame(tick);
  };
  const stop = () => {
    if (frame) cancelAnimationFrame(frame);
    frame = 0;
  };
  const disconnect = observeVisibility(element, value => {
    visible = value;
    if (value) start();
    else stop();
  }, options);
  start();
  return () => {
    visible = false;
    stop();
    disconnect();
  };
}

export function drawStar(ctx, x, y, radius, color, shadowColor = 'rgba(190,230,255,.35)') {
  const bucket = Math.max(0.6, Math.round(radius * 10) / 10);
  const key = `${bucket}|${color}|${shadowColor}`;
  let sprite = sprites.get(key);
  if (!sprite) {
    const blur = 8;
    const padding = blur + 2;
    const size = Math.ceil((bucket + padding) * 2);
    const scale = Math.min(devicePixelRatio || 1, 2);
    const canvas = document.createElement('canvas');
    canvas.width = Math.ceil(size * scale);
    canvas.height = Math.ceil(size * scale);
    const context = canvas.getContext('2d');
    context.scale(canvas.width / size, canvas.height / size);
    context.shadowBlur = blur;
    context.shadowColor = shadowColor;
    context.fillStyle = color;
    context.beginPath();
    context.arc(size / 2, size / 2, bucket, 0, Math.PI * 2);
    context.fill();
    sprite = { canvas, size };
    sprites.set(key, sprite);
  }
  ctx.drawImage(sprite.canvas, x - sprite.size / 2, y - sprite.size / 2, sprite.size, sprite.size);
}
