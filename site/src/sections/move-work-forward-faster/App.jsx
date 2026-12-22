import { useEffect, useRef } from 'react';
import './style.css';

// The source star field covers a larger page wrapper. This component renders
// the same density and depth within the isolated section.
function Stars({ section }) {
  const canvas = useRef(null);
  useEffect(() => {
    const el = canvas.current;
    const host = section.current;
    const ctx = el.getContext('2d');
    let frame, width, height, start = performance.now(), pointer = false;
    let position = { x: 0, y: 0 }, target = { x: 0, y: 0 };
    let moveStart = 0, from = { x: 0, y: 0 };
    let seed = 4832;
    const random = () => { seed = (seed * 16807) % 2147483647; return (seed - 1) / 2147483646; };
    const stars = Array.from({ length: 18 }, (_, i) => ({
      u: random(), v: random(), radius: .6 + random() * (i % 3 === 2 ? 1.6 : .8),
      blue: random() > .8, depth: i % 3 + 1
    }));
    const resize = () => {
      width = host.clientWidth; height = host.clientHeight;
      el.width = width; el.height = height;
    };
    const observer = new ResizeObserver(resize); observer.observe(host); resize();
    const move = e => {
      if (width < 992) return;
      pointer = true;
      from = { ...position }; moveStart = performance.now();
      const r = host.getBoundingClientRect();
      target = { x: (e.clientX / width - .5) * 6, y: ((e.clientY - r.top + 554) / 4003 - .5) * 6 };
    };
    host.addEventListener('pointermove', move);
    function draw(now) {
      ctx.clearRect(0, 0, width, height);
      if (width >= 992) {
        if (!pointer) {
          const t = ((now - start) / 20000) % 2;
          position = { x: 2 * (t < 1 ? t : 2 - t), y: t < 1 ? t : 2 - t };
        } else {
          const t = Math.min(1, (now - moveStart) / 600);
          const ease = 1 - (1 - t) ** 2;
          position.x = from.x + (target.x - from.x) * ease;
          position.y = from.y + (target.y - from.y) * ease;
        }
      } else position = { x: 0, y: 0 };
      for (const s of stars) {
        ctx.beginPath();
        ctx.shadowBlur = 8; ctx.shadowColor = 'rgba(190,230,255,.35)';
        ctx.fillStyle = s.blue ? '#bfe8ff' : 'rgba(250,245,245,.45)';
        ctx.arc(s.u * width + position.x * s.depth, s.v * height + position.y * s.depth, s.radius, 0, Math.PI * 2);
        ctx.fill();
      }
      frame = requestAnimationFrame(draw);
    }
    frame = requestAnimationFrame(draw);
    return () => { cancelAnimationFrame(frame); observer.disconnect(); host.removeEventListener('pointermove', move); };
  }, [section]);
  return <canvas className="stars" ref={canvas} aria-hidden="true" />;
}

export default function App() {
  const section = useRef(null);
  return <div>
    <section ref={section} className="work-section" aria-label="Take absolute control of your connection">
      <Stars section={section} />
      <div className="marquee">
        <div className="marquee-track">
          {[0, 1, 2].map(i => <div className="marquee-collection" key={i} aria-hidden={i > 0 ? 'true' : undefined}>
            <p>Take absolute <span>control</span> of your connection</p>
            <svg className="marquee-rocket" viewBox="0 0 64 64" aria-hidden="true" focusable="false">
              <path fill="#faf5f5" d="M32 5c9 7 14 16 14 27 0 8-3 15-8 21l-6-5-6 5c-5-6-8-13-8-21C18 21 23 12 32 5Z" />
              <circle cx="32" cy="25" r="5" fill="#000" />
              <path fill="#ffa8bb" d="m18 36-8 3 8 8 6-5-2-6Zm28 0 8 3-8 8-6-5 2-6Z" />
              <path fill="#fff58c" d="M27 48h10l-5 11-5-11Z" />
            </svg>
          </div>)}
        </div>
      </div>
    </section>
  </div>;
}
