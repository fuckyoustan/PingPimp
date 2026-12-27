import { useEffect, useRef, useState } from 'react';
import { motion, useAnimate, useReducedMotion } from 'framer-motion';
import { ease, spring, MotionButton, MotionLink } from './MotionPrimitives';

const clamp = (value, min, max) => Math.max(min, Math.min(max, value));

function carouselLayout(width, viewportHeight, count, position) {
  const small = width < 560 ? 48 : 56;
  let large, medium = 0, n = 1;
  if (width < 560) large = width - small - 8;
  else {
    let best;
    for (let c = 1; c <= 6; c++) {
      const l = (width - small - (c + 1) * 8) / (c + 0.5);
      if (l >= 220 && (!best || Math.abs(l - 300) < Math.abs(best.l - 300))) best = { n: c, l };
    }
    best ||= { n: 1, l: (width - small - 16) / 1.5 };
    n = best.n; large = best.l; medium = large / 2;
  }
  const pattern = [...Array(n).fill(large), ...(medium ? [medium] : []), small];
  const maxStart = Math.max(0, count - pattern.length);
  const last = count <= pattern.length ? 0 : maxStart + 1;
  const pos = clamp(position, 0, last);
  const firstLarge = pos <= maxStart ? pos : Math.max(0, count - n);
  const lastLarge = Math.min(count - 1, firstLarge + n - 1);
  const start = pos <= maxStart ? pos : count - pattern.length;
  const sizes = pos <= maxStart ? pattern : [...pattern].reverse();
  const cells = Array.from({ length: count }, (_, i) => {
    const k = i - start;
    return { x: k < 0 ? 0 : k >= sizes.length ? width : sizes.slice(0, k).reduce((sum, size) => sum + size + 8, 0),
      width: k < 0 || k >= sizes.length ? 0 : sizes[k], large: i >= firstLarge && i <= lastLarge };
  });
  let height = Math.min(Math.round(large * 2384 / 1080), 720);
  if (width < 560) height = Math.min(height, Math.round(viewportHeight * 0.62));
  return { cells, firstLarge, lastLarge, last, pos, large, height };
}

function Icon({ children }) { return <span className="ms" aria-hidden="true">{children}</span>; }

export default function ScreensMotion({ shots }) {
  const reduced = useReducedMotion();
  const carousel = useRef(null);
  const opener = useRef(null);
  const drag = useRef(null);
  const moved = useRef(false);
  const wheelTime = useRef(0);
  const [size, setSize] = useState(null);
  const [pos, setPos] = useState(0);
  const [selected, setSelected] = useState(0);
  const [shown, setShown] = useState(false);
  const [dialog, animate] = useAnimate();
  const layout = size ? carouselLayout(size.width, size.height, shots.length, pos) : null;
  const first = layout?.firstLarge ?? 0;
  const last = layout?.lastLarge ?? 0;
  const transition = reduced ? { duration: 0 } : spring;
  const shot = shots[selected];

  useEffect(() => {
    const measure = () => setSize({ width: carousel.current.clientWidth, height: window.innerHeight });
    measure();
    const observer = new ResizeObserver(measure);
    observer.observe(carousel.current);
    window.addEventListener('resize', measure);
    return () => { observer.disconnect(); window.removeEventListener('resize', measure); };
  }, []);

  function positionFor(index) {
    if (!layout) return 0;
    for (let p = 0; p <= layout.last; p++) {
      const next = carouselLayout(size.width, size.height, shots.length, p);
      if (index >= next.firstLarge && index <= next.lastLarge) return p;
    }
    return layout.last;
  }
  function go(position) {
    if (!layout) return;
    const nextPos = clamp(position, 0, layout.last);
    const next = carouselLayout(size.width, size.height, shots.length, nextPos);
    const focused = [...carousel.current.querySelectorAll('.it')].indexOf(document.activeElement);
    if (focused >= 0 && next.cells[focused].width < 1) carousel.current.focus({ preventScroll: true });
    setPos(nextPos);
  }
  function open(index, event) {
    opener.current = event.currentTarget;
    setSelected(index); setShown(true);
  }
  function switchImage(index) { setSelected((index + shots.length) % shots.length); }

  useEffect(() => {
    const node = dialog.current;
    if (shown && !node.open) node.showModal();
    if (!node.open) return;
    let cancelled = false;
    const animation = animate(node, { opacity: shown ? 1 : 0, y: reduced ? 0 : shown ? 0 : 32,
      scale: reduced ? 1 : shown ? 1 : 0.94, '--scrim': shown ? 0.62 : 0 }, { duration: reduced ? 0 : 0.25, ease });
    animation.then(() => {
      if (shown || cancelled) return;
      node.close();
      setPos(positionFor(selected));
      // The selected group may hide the original opener; the region is a safe return target.
      queueMicrotask(() => {
        const target = opener.current;
        if (target?.isConnected && !target.closest('[inert]')) target.focus({ preventScroll: true });
        else carousel.current.focus({ preventScroll: true });
      });
    });
    return () => { cancelled = true; animation.stop(); };
  }, [shown, reduced, animate]);

  return <>
    <div className="car">
      <div className={`cv${layout ? ' ready' : ''}`} id="cv" ref={carousel} role="region" aria-roledescription="carousel"
        aria-label="PingPimp screenshots" tabIndex={0} style={layout ? { height: layout.height, '--L': `${layout.large}px` } : undefined}
        onKeyDown={event => {
          const target = { ArrowRight: layout?.pos + 1, ArrowLeft: layout?.pos - 1, Home: 0, End: layout?.last }[event.key];
          if (target !== undefined) { event.preventDefault(); go(target); }
        }}
        onPointerDown={event => { drag.current = { x: event.clientX, id: event.pointerId }; moved.current = false; }}
        onPointerMove={event => {
          if (drag.current && Math.abs(event.clientX - drag.current.x) > 8) {
            moved.current = true;
            if (!carousel.current.hasPointerCapture(event.pointerId)) carousel.current.setPointerCapture(event.pointerId);
          }
        }}
        onPointerUp={event => {
          if (!drag.current) return;
          const dx = event.clientX - drag.current.x;
          drag.current = null;
          if (Math.abs(dx) > 40) go(layout.pos + (dx < 0 ? 1 : -1));
        }}
        onPointerCancel={() => { drag.current = null; moved.current = false; }}
        onWheel={event => {
          if (Math.abs(event.deltaX) <= Math.abs(event.deltaY) || Math.abs(event.deltaX) <= 12) return;
          if (Date.now() - wheelTime.current > 420) { wheelTime.current = Date.now(); go(layout.pos + (event.deltaX > 0 ? 1 : -1)); }
        }}>
        {shots.map((item, i) => {
          const cell = layout?.cells[i];
          return <motion.a key={item.file} href={item.file} draggable={false} className={`it${cell?.large ? ' lg' : ''}`}
            data-label={item.label} aria-label={`${item.label}, ${i + 1} of ${shots.length}, open full size`}
            inert={cell && cell.width < 1 ? true : undefined} aria-hidden={cell && cell.width < 1 ? true : undefined}
            initial={false} animate={cell ? { x: cell.x, width: cell.width } : {}}
            transition={transition}
            onClick={event => {
              event.preventDefault();
              if (moved.current) { moved.current = false; return; }
              if (!cell || cell.large) open(i, event); else go(positionFor(i));
            }} onDragStart={event => event.preventDefault()}>
            <motion.img src={item.file} width="720" height="1589" loading={i ? 'lazy' : undefined} alt={item.alt}
              draggable={false}
              initial={false} whileHover={!reduced && cell?.large ? { scale: 1.035 } : {}} whileTap={!reduced && cell?.large ? { scale: 0.97 } : {}}
              transition={transition} />
            <motion.span className="lbl" initial={false} animate={{ opacity: !cell || cell.large ? 1 : 0, y: reduced || !cell || cell.large ? 0 : 8 }} transition={transition}>{item.label}</motion.span>
          </motion.a>;
        })}
      </div>
      <div className="ctl">
        <span className="cnt" id="cnt" aria-live="polite">{first === last ? first + 1 : `${first + 1} to ${last + 1}`} of {shots.length}</span>
        <MotionLink className="btn t" id="all" href={shots[first]?.file || shots[0].file} aria-label="View all screenshots" onClick={event => { event.preventDefault(); open(first, event); }}><Icon>grid_view</Icon><span className="tx">View all screenshots</span></MotionLink>
        <MotionButton className="ibtn tn" id="prev" aria-label="Previous screenshots" disabled={layout ? layout.pos === 0 : true} onClick={() => go(layout.pos - 1)}><Icon>chevron_left</Icon></MotionButton>
        <MotionButton className="ibtn tn" id="next" aria-label="Next screenshots" disabled={!layout || layout.pos === layout.last} onClick={() => go(layout.pos + 1)}><Icon>chevron_right</Icon></MotionButton>
      </div>
    </div>
    <dialog className="vw" id="vw" ref={dialog} aria-labelledby="vtitle" onCancel={event => { event.preventDefault(); setShown(false); }}
      onClick={event => { if (event.target === event.currentTarget) setShown(false); }}
      onKeyDown={event => {
        if (event.key === 'ArrowRight' || event.key === 'ArrowLeft') { event.preventDefault(); switchImage(selected + (event.key === 'ArrowRight' ? 1 : -1)); }
      }}>
      <div className="vh"><h3 id="vtitle">{shot.label}</h3><span className="vc" id="vcount" aria-live="polite">{selected + 1} of {shots.length}</span>
        <MotionButton className="ibtn" id="vclose" aria-label="Close viewer" onClick={() => setShown(false)}><Icon>close</Icon></MotionButton></div>
      <div className="vb">
        <MotionButton className="ibtn tn" id="vprev" aria-label="Previous screenshot" onClick={() => switchImage(selected - 1)}><Icon>chevron_left</Icon></MotionButton>
        <motion.img key={shot.file} id="vimg" src={shot.file} alt={shot.alt} width="720" height="1589"
          initial={reduced ? false : { opacity: 0.25, scale: 0.985 }} animate={{ opacity: 1, scale: 1 }} transition={{ duration: reduced ? 0 : 0.25, ease }} />
        <MotionButton className="ibtn tn" id="vnext" aria-label="Next screenshot" onClick={() => switchImage(selected + 1)}><Icon>chevron_right</Icon></MotionButton>
      </div>
      <div className="vt" id="vthumbs">{shots.map((item, i) => <motion.button key={item.file} type="button" aria-label={`${item.label}, ${i + 1} of ${shots.length}`}
        aria-current={i === selected ? 'true' : 'false'} onClick={() => switchImage(i)} initial={false}
        animate={{ opacity: i === selected ? 1 : 0.6, y: reduced || i !== selected ? 0 : -4, borderRadius: i === selected ? 20 : 14 }}
        whileHover={{ opacity: 1 }} transition={transition}>
        <img src={item.file} alt="" width="52" height="96" loading="lazy" />
      </motion.button>)}</div>
    </dialog>
  </>;
}
