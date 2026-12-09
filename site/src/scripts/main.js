<!--
PingPimp site interactions.
Theme, menu, reveal-on-scroll, the floating emoji background, hero
parallax and tilt (one lerp-smoothed rAF engine that sleeps when
settled), sticky stacking panels, ticker pause, the M3 multi-browse
carousel and the screenshot viewer. The .js class on <html> (set by an
inline head script, together with the saved theme) gates the JS-only
layout, so the page still works without JavaScript.
-->
<script>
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

  /* floating emoji background, after the exteraGram website reference:
     one fixed canvas behind the page. Emojis spawn near the bottom edge
     and drift upward with a gentle sway, slow rotation and a soft scale
     pulse - all delta-time based, so the speed is identical at any frame
     rate. It stays completely off for prefers-reduced-motion and sleeps
     with the tab (requestAnimationFrame pauses on hidden tabs). */
  (function () {
    var c = document.getElementById('fx');
    if (!c || !c.getContext || rm) return;
    var ctx = c.getContext('2d');
    var SET = ['⚡', '🚀', '📶', '📡', '🌐', '🔥', '💪', '🎮', '❤️', '👍', '✨', '🏆', '🎯', '⚙️'];
    var dpr = 1, W = 0, H = 0, live = [], MAX = 34, MIN = 15;
    function size() {
      dpr = Math.min(2, window.devicePixelRatio || 1);
      W = window.innerWidth; H = window.innerHeight;
      c.width = Math.round(W * dpr); c.height = Math.round(H * dpr);
      ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
      ctx.textAlign = 'center'; ctx.textBaseline = 'middle';
    }
    function spawn(scatter) {
      var s = 15 + Math.random() * 21;
      live.push({
        ch: SET[(Math.random() * SET.length) | 0],
        x0: 18 + Math.random() * (W - 36),
        y: scatter ? Math.random() * H : H + s * 1.5,
        v: .016 + Math.random() * .03,
        rot: Math.random() * 360,
        rv: (Math.random() * 2 - 1) * .0055,
        s: s,
        ph: Math.random() * 6.28,
        amp: 8 + Math.random() * 26,
        w: .00045 + Math.random() * .0007,
        o: .07 + Math.random() * .1
      });
    }
    var last = 0;
    function draw(t) {
      requestAnimationFrame(draw);
      var d = Math.min(200, t - last); last = t;
      if (live.length < MIN) { while (live.length < MIN) spawn(true) }
      else if (live.length < MAX && Math.random() < .04) spawn(false);
      ctx.clearRect(0, 0, W, H);
      for (var i = live.length - 1; i >= 0; i--) {
        var e = live[i];
        e.y -= e.v * d;
        e.rot += e.rv * d;
        if (e.y < -e.s) { live.splice(i, 1); continue }
        var k = e.y / H;
        var a = e.o * Math.min(1, (1 - k) * 6) * Math.min(1, k * 5);
        var sc = 1 + Math.sin(t * .0011 + e.ph) * .12;
        ctx.save();
        ctx.translate(e.x0 + Math.sin(t * e.w + e.ph) * e.amp, e.y);
        ctx.rotate(e.rot * Math.PI / 180);
        ctx.scale(sc, sc);
        ctx.globalAlpha = a;
        ctx.font = e.s + 'px "Segoe UI Emoji","Apple Color Emoji","Noto Color Emoji",sans-serif';
        ctx.fillText(e.ch, 0, 0);
        ctx.restore();
      }
    }
    size();
    window.addEventListener('resize', function () { size() }, { passive: true });
    requestAnimationFrame(function (t) { last = t; draw(t) });
  })();

  /* scroll + hero: one lerp engine. The header surface flips instantly,
     while the hero parallax, the pointer tilt and the stacking-panel
     scale ease toward their targets every frame; the engine sleeps once
     everything has settled (battery friendly, frame-continuous). */
  var stage = document.getElementById('stage');
  var phs = [].slice.call(document.querySelectorAll('.ph'));
  var sps = [].slice.call(document.querySelectorAll('.sp'));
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

  /* ticker pause */
  var tk = document.getElementById('ticker'), pb = document.getElementById('pause');
  pb.addEventListener('click', function () { var p = tk.classList.toggle('paused'); pb.setAttribute('aria-pressed', p);
    pb.setAttribute('aria-label', p ? 'Resume the scrolling ticker' : 'Pause the scrolling ticker');
    pb.firstElementChild.textContent = p ? 'play_arrow' : 'pause';
  });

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
      if (w < 1) { it.setAttribute('inert', ''); it.setAttribute('aria-hidden', 'true') }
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
     the image with an emphasized fade, and the hero phones open it too. */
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
  /* the hero phones are buttons now: tapping one opens the fullscreen
     viewer on that screenshot */
  phs.forEach(function (p) {
    p.addEventListener('click', function () {
      var i = parseInt(p.dataset.shot, 10);
      openViewer(isNaN(i) ? 0 : i);
    });
  });
})();
</script>
