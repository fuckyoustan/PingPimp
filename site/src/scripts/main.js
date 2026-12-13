/* PingPimp site interactions.
   Theme, menu, reveal-on-scroll, hero parallax and tilt (one
   lerp-smoothed rAF engine that sleeps when settled), sticky stacking
   panels, the M3 multi-browse carousel, the 3D hero screenshot popup
   and the screenshot viewer. The .js class on <html> (set by an inline
   head script, together with the saved theme) gates the JS-only
   layout, so the page still works without JavaScript. */
(function () {
  var rm = matchMedia('(prefers-reduced-motion: reduce)').matches;
  var fine = matchMedia('(pointer:fine)').matches;
  var root = document.documentElement;
  function clamp(v, a, b) { return Math.max(a, Math.min(b, v)) }

  /* theme */
  var tb = document.getElementById('theme');
  var mc = document.querySelector('meta[name="theme-color"]');
  function cur() { var t = root.getAttribute('data-theme'); return t || (matchMedia('(prefers-color-scheme: dark)').matches ? 'dark' : 'light') }
  function ico() {
    tb.firstElementChild.textContent = cur() === 'dark' ? 'light_mode' : 'dark_mode';
    if (mc) mc.setAttribute('content', cur() === 'dark' ? '#0e1415' : '#f5fafb');
  }
  ico();
  tb.addEventListener('click', function () {
    var n = cur() === 'dark' ? 'light' : 'dark';
    root.setAttribute('data-theme', n);
    try { localStorage.setItem('pp-theme', n) } catch (e) { }
    ico();
  });

  /* menu */
  var mb = document.getElementById('menu'), lk = document.getElementById('links');
  function closeMenu() { lk.classList.remove('open'); mb.setAttribute('aria-expanded', 'false'); mb.firstElementChild.textContent = 'menu' }
  mb.addEventListener('click', function () { var o = lk.classList.toggle('open'); mb.setAttribute('aria-expanded', o); mb.firstElementChild.textContent = o ? 'close' : 'menu' });
  lk.addEventListener('click', function (e) { if (e.target.closest('a')) closeMenu() });
  document.addEventListener('keydown', function (e) { if (e.key === 'Escape' && lk.classList.contains('open')) { closeMenu(); mb.focus() } });

  var hd = document.getElementById('hd');

  /* reveal on scroll */
  var hero = document.getElementById('hero');
  requestAnimationFrame(function () { hero.classList.add('in') });
  if ('IntersectionObserver' in window) {
    var io = new IntersectionObserver(function (es) { es.forEach(function (e) { if (e.isIntersecting) { e.target.classList.add('in'); io.unobserve(e.target) } }) }, { threshold: .12, rootMargin: '0px 0px -6% 0px' });
    document.querySelectorAll('.rv').forEach(function (el) { io.observe(el) });
  } else { document.querySelectorAll('.rv').forEach(function (el) { el.classList.add('in') }) }

  /* scroll + hero: one lerp engine. The header surface flips instantly,
     while the hero parallax, the pointer tilt and the stacking-panel
     scale ease toward their targets every frame; the engine sleeps once
     everything has settled (battery friendly, frame-continuous). */
  var stage = document.getElementById('stage');
  var phs = [].slice.call(document.querySelectorAll('.ph'));
  var sps = [].slice.call(document.querySelectorAll('.sp'));
  var fan = document.querySelector('.fan');

  /* keep the screenshot fan inside the window: on mid-size screens the
     stage column is narrow and the fan is designed to bleed past it, so
     the whole fan scales down (via --fs on the wrapper) just enough to
     fit. Measured from the real layout, so it is exact at any width. */
  function fitFan() {
    if (!fan || !phs.length) return;
    var fr = fan.getBoundingClientRect();
    if (fr.width < 2) return;
    var cur = parseFloat(fan.style.getPropertyValue('--fs'));
    if (isNaN(cur)) cur = 1;
    var mn = 1e9, mx = -1e9;
    for (var i = 0; i < phs.length; i++) {
      var r = phs[i].getBoundingClientRect();
      mn = Math.min(mn, r.left); mx = Math.max(mx, r.right);
    }
    var center = (fr.left + fr.right) / 2;
    var allowed = Math.min(window.innerWidth - 8 - center, center - 8);
    var half = Math.max(1, (mx - mn) / 2 / cur);   /* unscaled extent */
    var fs = Math.min(1, allowed / half);
    fan.style.setProperty('--fs', fs.toFixed(4));
  }
  fitFan();
  window.addEventListener('resize', function () { fitFan() }, { passive: true });
  window.addEventListener('load', function () { fitFan(); setTimeout(fitFan, 2000) });
  if ('ResizeObserver' in window) new ResizeObserver(function () { fitFan() }).observe(document.getElementById('hero'));

  var st = { sy: 0, px: 0, py: 0 }, tg = { sy: 0, px: 0, py: 0 }, live = false;
  function apply() {
    phs.forEach(function (p, i) {
      var d = i === 2 ? 1 : 1.6;
      p.style.setProperty('--py', (-st.sy * parseFloat(p.dataset.speed) * 3).toFixed(1) + 'px');
      p.style.setProperty('--ry', (st.px * 10 * d).toFixed(2) + 'deg');
      p.style.setProperty('--rx', (-st.py * 8 * d).toFixed(2) + 'deg');
    });
    sps.forEach(function (p, i) {
      if (i === sps.length - 1) return;
      var r = p.getBoundingClientRect(), nr = sps[i + 1].getBoundingClientRect();
      var d = nr.top - r.top;
      var t = clamp((r.height - d) / Math.max(1, r.height - 18), 0, 1);
      if (r.top > 200) t = 0;
      p.style.transform = t ? 'scale(' + (1 - t * .06).toFixed(4) + ')' : '';
    });
  }
  function step() {
    tg.sy = Math.min(window.scrollY, 1500);
    st.sy += (tg.sy - st.sy) * .085;
    st.px += (tg.px - st.px) * .1;
    st.py += (tg.py - st.py) * .1;
    var settled = Math.abs(tg.sy - st.sy) < .25
      && Math.abs(tg.px - st.px) < .002 && Math.abs(tg.py - st.py) < .002;
    if (settled) { st.sy = tg.sy; st.px = tg.px; st.py = tg.py; live = false }
    apply();
    if (!live) return;
    requestAnimationFrame(step);
  }
  function kick() { if (rm || live) return; live = true; requestAnimationFrame(step) }
  function onScroll() {
    hd.classList.toggle('scrolled', window.scrollY > 8);
    kick();
  }
  window.addEventListener('scroll', onScroll, { passive: true }); onScroll();
  if (!rm && fine && stage) {
    stage.addEventListener('pointermove', function (e) {
      var r = stage.getBoundingClientRect();
      tg.px = (e.clientX - r.left) / r.width - .5;
      tg.py = (e.clientY - r.top) / r.height - .5;
      kick();
    });
    stage.addEventListener('pointerleave', function () { tg.px = 0; tg.py = 0; kick() });
  }
  apply();

  /* magnetic primary button */
  if (!rm && fine) {
    document.querySelectorAll('.mag').forEach(function (b) {
      b.addEventListener('pointermove', function (e) { var r = b.getBoundingClientRect();
        b.style.transform = 'translate(' + (((e.clientX - r.left) / r.width - .5) * 10).toFixed(1) + 'px,' + (((e.clientY - r.top) / r.height - .5) * 8).toFixed(1) + 'px)' });
      b.addEventListener('pointerleave', function () { b.style.transform = '' });
    });
  }

  /* M3 multi-browse carousel: large items, one medium, one small, 8px gaps, 28px corners.
     Hero layout (large + small) on narrow screens. Items clip instead of scaling. */
  var cv = document.getElementById('cv');
  var items = [].slice.call(cv.querySelectorAll('.it'));
  var N = items.length, GAP = 8, RATIO = 2384 / 1080;
  var pos = 0, stops = 1, nL = 1, winLen = 2, maxStart = 0, cfg = {};
  var cnt = document.getElementById('cnt'), bp = document.getElementById('prev'), bn = document.getElementById('next');

  function pattern() { var a = []; for (var k = 0; k < nL; k++)a.push(cfg.L); if (cfg.M)a.push(cfg.M); a.push(cfg.S); return a }
  function largeRange(p) { return p <= maxStart ? [p, Math.min(N - 1, p + nL - 1)] : [Math.max(0, N - nL), N - 1] }
  function layout() {
    var W = cv.clientWidth, S = W < 560 ? 48 : 56, L, M, n;
    if (W < 560) { n = 1; M = 0; L = W - S - GAP }
    else {
      var best = null;
      for (var c = 1; c <= 6; c++) { var l = (W - S - (c + 1) * GAP) / (c + .5); if (l >= 220 && (!best || Math.abs(l - 300) < Math.abs(best.l - 300)))best = { n: c, l: l } }
      if (!best)best = { n: 1, l: (W - S - 2 * GAP) / 1.5 };
      n = best.n; L = best.l; M = L / 2;
    }
    var H = Math.min(Math.round(L * RATIO), 720);
    /* phones: keep the carousel below ~2/3 of the viewport height so one
       screenshot never swallows a small screen; items clip, not scale. */
    if (W < 560) H = Math.min(H, Math.round(window.innerHeight * .62));
    nL = n; cfg = { L: L, M: M, S: S };
    winLen = nL + (M ? 1 : 0) + 1;
    maxStart = Math.max(0, N - winLen);
    stops = N <= winLen ? 1 : maxStart + 2;
    pos = clamp(pos, 0, stops - 1);
    cv.style.height = H + 'px';
    cv.style.setProperty('--L', L + 'px');
    var pat = pattern(), ws, sizes;
    if (pos <= maxStart) { ws = pos; sizes = pat }
    else { ws = N - winLen; sizes = pat.slice().reverse() }
    var xs = 0, lg = largeRange(pos);
    items.forEach(function (it, i) {
      var k = i - ws, w = 0, x = 0;
      if (k < 0) { x = 0; w = 0 }
      else if (k >= sizes.length) { x = W; w = 0 }
      else {
        for (var j = 0; j < k; j++)x += sizes[j] + GAP;
        w = sizes[k];
      }
      it.style.width = Math.max(0, w).toFixed(1) + 'px';
      it.style.transform = 'translateX(' + x.toFixed(1) + 'px)';
      it.classList.toggle('lg', i >= lg[0] && i <= lg[1] && w >= L * .95);
      if (w < 1) {
        // Keep arrow-key navigation in the carousel when the focused item
        // moves out of view; making a focused button inert otherwise blurs it.
        if (it.contains(document.activeElement)) cv.focus({ preventScroll: true });
        it.setAttribute('inert', ''); it.setAttribute('aria-hidden', 'true');
      }
      else { it.removeAttribute('inert'); it.removeAttribute('aria-hidden') }
    });
    var a = lg[0] + 1, b = lg[1] + 1;
    cnt.textContent = (a === b ? a : a + ' to ' + b) + ' of ' + N;
    bp.disabled = pos <= 0; bn.disabled = pos >= stops - 1;
  }
  function go(p) { pos = clamp(p, 0, stops - 1); layout() }
  function posFor(i) { for (var p = 0; p < stops; p++) { var r = largeRange(p); if (i >= r[0] && i <= r[1])return p } return stops - 1 }
  bp.addEventListener('click', function () { go(pos - 1) });
  bn.addEventListener('click', function () { go(pos + 1) });
  cv.addEventListener('keydown', function (e) {
    if (e.key === 'ArrowRight') { go(pos + 1); e.preventDefault() }
    else if (e.key === 'ArrowLeft') { go(pos - 1); e.preventDefault() }
    else if (e.key === 'Home') { go(0); e.preventDefault() }
    else if (e.key === 'End') { go(stops - 1); e.preventDefault() }
  });
  var sx = null, moved = false, lastWheel = 0;
  cv.addEventListener('pointerdown', function (e) { sx = e.clientX; moved = false });
  cv.addEventListener('pointermove', function (e) { if (sx !== null && Math.abs(e.clientX - sx) > 8)moved = true });
  function endDrag(e) {
    if (sx === null) return;
    var dx = e.clientX - sx; sx = null;
    if (Math.abs(dx) > 40) { go(pos + (dx < 0 ? 1 : -1)) }
  }
  cv.addEventListener('pointerup', endDrag);
  cv.addEventListener('pointercancel', function () { sx = null });
  cv.addEventListener('wheel', function (e) {
    if (Math.abs(e.deltaX) > Math.abs(e.deltaY) && Math.abs(e.deltaX) > 12) {
      e.preventDefault();
      var t = Date.now(); if (t - lastWheel > 420) { lastWheel = t; go(pos + (e.deltaX > 0 ? 1 : -1)) }
    }
  }, { passive: false });
  items.forEach(function (it, i) {
    it.addEventListener('click', function () {
      if (moved) { moved = false; return }
      if (it.classList.contains('lg'))openViewer(i); else go(posFor(i));
    });
  });
  layout();
  requestAnimationFrame(function () { cv.classList.add('ready') });
  /* viewport scrollbar mode can flip after first paint (mobile overlay
     scrollbars activating), which changes the measured width without the
     ResizeObserver noticing - so re-layout on window resize and load. */
  window.addEventListener('resize', function () { layout() }, { passive: true });
  window.addEventListener('load', function () { requestAnimationFrame(layout) });
  if ('ResizeObserver' in window) {
    var lastW = cv.clientWidth;
    new ResizeObserver(function () { if (cv.clientWidth !== lastW) { lastW = cv.clientWidth; cv.classList.remove('ready'); layout(); requestAnimationFrame(function () { cv.classList.add('ready') }) } }).observe(cv);
  }

  /* viewer: all screenshots, full size. The dialog rises in with the
     soft spring token and closes in reverse; switching screenshots dips
     the image with an emphasized fade. Opened from the Screens
     carousel, never from the hero fan. */
  var vw = document.getElementById('vw'), vimg = document.getElementById('vimg'), vtitle = document.getElementById('vtitle'), vcount = document.getElementById('vcount'), vth = document.getElementById('vthumbs');
  var vi = 0, thumbs = [], vclosing = false;
  items.forEach(function (it, i) {
    var im = it.querySelector('img');
    var b = document.createElement('button'); b.type = 'button'; b.setAttribute('aria-label', it.dataset.label + ', ' + (i + 1) + ' of ' + N);
    var t = document.createElement('img'); t.src = im.getAttribute('src'); t.alt = ''; t.width = 52; t.height = 96; t.loading = 'lazy';
    b.appendChild(t); b.addEventListener('click', function () { showV(i) }); vth.appendChild(b); thumbs.push(b);
  });
  function showV(i) {
    vi = (i + N) % N;
    var it = items[vi], im = it.querySelector('img');
    vimg.src = im.getAttribute('src'); vimg.alt = im.getAttribute('alt');
    vtitle.textContent = it.dataset.label; vcount.textContent = (vi + 1) + ' of ' + N;
    if (!rm) { vimg.classList.remove('sw'); void vimg.offsetWidth; vimg.classList.add('sw') }
    thumbs.forEach(function (b, j) { b.setAttribute('aria-current', j === vi ? 'true' : 'false') });
  }
  function openViewer(i) { showV(i); if (!vw.open)vw.showModal() }
  function closeViewer() {
    if (vclosing) return;
    vclosing = true;
    vw.classList.add('closing');
    setTimeout(function () { vclosing = false; vw.classList.remove('closing'); vw.close() }, rm ? 0 : 290);
  }
  document.getElementById('all').addEventListener('click', function () { openViewer(largeRange(pos)[0]) });
  document.getElementById('vprev').addEventListener('click', function () { showV(vi - 1) });
  document.getElementById('vnext').addEventListener('click', function () { showV(vi + 1) });
  document.getElementById('vclose').addEventListener('click', closeViewer);
  vw.addEventListener('click', function (e) { if (e.target === vw)closeViewer() });
  vw.addEventListener('cancel', function (e) { e.preventDefault(); closeViewer() });
  vw.addEventListener('keydown', function (e) {
    if (e.key === 'ArrowRight') { showV(vi + 1); e.preventDefault() }
    else if (e.key === 'ArrowLeft') { showV(vi - 1); e.preventDefault() }
  });
  vw.addEventListener('close', function () { go(posFor(vi)) });

  /* the hero phones are buttons: press dips one toward the glass, a
     click pops it out toward the camera in 3D (scale + z-travel + a
     light pitch) and holds it there as a popup - the screenshot stays
     in the fan and the fullscreen viewer never opens from the hero. A
     second click, a pointer down anywhere else, or Escape settles the
     phone back. Reduced motion toggles the popped state without the
     flight. */
  phs.forEach(function (p) {
    var popped = false, raf = 0, k = 0;
    function paint(v) {
      k = v;
      p.style.setProperty('--pk', (1 + .2 * v).toFixed(4));
      p.style.setProperty('--pz', Math.round(140 * v) + 'px');
      p.style.setProperty('--prx', (-7 * v).toFixed(2) + 'deg');
    }
    function rest() {
      p.style.removeProperty('--pk');
      p.style.removeProperty('--pz');
      p.style.removeProperty('--prx');
      p.classList.remove('pop');
    }
    p.addEventListener('pointerdown', function () {
      if (!rm && !popped) p.classList.add('prs');
    });
    function unpress() { p.classList.remove('prs') }
    p.addEventListener('pointerup', unpress);
    p.addEventListener('pointercancel', unpress);
    p.addEventListener('pointerleave', unpress);
    function setPop(to) {
      popped = to;
      p.setAttribute('aria-pressed', to ? 'true' : 'false');
      if (to) p.classList.add('pop');
      if (rm) {
        paint(to);
        if (!to) rest();
        return;
      }
      if (raf) cancelAnimationFrame(raf);
      var t0 = performance.now(), from = k, D = to ? 560 : 460;
      (function anim(now) {
        var u = Math.min(1, (now - t0) / D);
        var e = to
          ? 1 + 2.70158 * Math.pow(u - 1, 3) + 1.70158 * Math.pow(u - 1, 2)  /* easeOutBack */
          : 1 - Math.pow(1 - u, 3);                                            /* easeOutCubic */
        paint(from + (to - from) * e);
        if (u < 1) raf = requestAnimationFrame(anim);
        else {
          raf = 0; paint(to);
          if (!to) rest();
        }
      })(t0);
    }
    p.addEventListener('click', function () { unpress(); setPop(!popped) });
    p.ppSettle = function () { if (popped) setPop(0) };
  });
  /* a pointer down away from the fan (or Escape) settles any popped phone */
  document.addEventListener('pointerdown', function (e) {
    phs.forEach(function (p) { if (p.ppSettle && !p.contains(e.target)) p.ppSettle() });
  });
  document.addEventListener('keydown', function (e) {
    if (e.key === 'Escape') phs.forEach(function (p) { if (p.ppSettle) p.ppSettle() });
  });
})();
