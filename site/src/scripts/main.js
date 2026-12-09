/* PingPimp site interactions.
   Theme, menu, reveal-on-scroll, the particle field background, hero
   parallax and tilt (one lerp-smoothed rAF engine that sleeps when
   settled), sticky stacking panels, ticker pause, the M3 multi-browse
   carousel, the 3D screenshot pop and the screenshot viewer. The .js
   class on <html> (set by an inline head script, together with the saved
   theme) gates the JS-only layout, so the page still works without
   JavaScript. */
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

  /* particle field, after the reference video: a slow organic dot cloud
     in the PingPimp palette flowing on a noise field. As you scroll it
     reshapes itself the way the reference morphs between formations -
     silk wave (hero) -> double helix (features) -> orbit disc (screens)
     -> ambient dust (rest). Each particle departs on its own staggered
     delay so the swarm reorganizes instead of snapping, and particles
     mid-flight go soft, like a defocus blur. The cursor is a lens: dots
     it touches smear out of focus and are gently pushed aside, then
     ease back. All delta-time based, off for prefers-reduced-motion,
     asleep with the tab (rAF pauses on hidden tabs). */
  (function () {
    var c = document.getElementById('fx');
    if (!c || !c.getContext || rm) return;
    var ctx = c.getContext('2d');
    var coarse = matchMedia('(pointer:coarse)').matches;

    var W = 0, H = 0, A = [0, 1, 2, 3], P = [], PAL = null, SPR = null, glow = false;
    var ptr = { x: -9e3, y: -9e3, tx: -9e3, ty: -9e3, on: false };
    var t = 0, last = 0;

    function pal() {
      /* PingPimp tokens: petrol teal and cyan in dark, soft warm accents.
         [rgb, alpha, weight] - the weight drives how many dots get it. */
      return cur() === 'dark' ? [
        ['130,210,228', .5, 15], ['183,234,247', .6, 8],
        ['96,178,199', .34, 8], ['255,181,151', .48, 5]
      ] : [
        ['35,140,160', .5, 16], ['13,85,101', .46, 8],
        ['23,116,138', .4, 8], ['140,74,47', .44, 5]
      ];
    }
    function sprite(rgb, soft) {
      var s = document.createElement('canvas'); s.width = s.height = 64;
      var g = s.getContext('2d');
      var rg = g.createRadialGradient(32, 32, 0, 32, 32, 32);
      if (soft === 2) {
        /* lens: brighter core, tighter falloff - reads as attached to
           the pointer instead of ambient haze */
        rg.addColorStop(0, 'rgba(' + rgb + ',.75)');
        rg.addColorStop(.3, 'rgba(' + rgb + ',.3)');
        rg.addColorStop(1, 'rgba(' + rgb + ',0)');
      } else if (soft) {
        rg.addColorStop(0, 'rgba(' + rgb + ',.5)');
        rg.addColorStop(.45, 'rgba(' + rgb + ',.16)');
        rg.addColorStop(1, 'rgba(' + rgb + ',0)');
      } else {
        rg.addColorStop(0, 'rgba(' + rgb + ',1)');
        rg.addColorStop(.38, 'rgba(' + rgb + ',.6)');
        rg.addColorStop(.62, 'rgba(' + rgb + ',.16)');
        rg.addColorStop(1, 'rgba(' + rgb + ',0)');
      }
      g.fillStyle = rg; g.fillRect(0, 0, 64, 64);
      return s;
    }
    function build() {
      PAL = pal(); glow = cur() === 'dark';
      SPR = [];
      for (var i = 0; i < PAL.length; i++) SPR.push({ s: sprite(PAL[i][0], false), f: sprite(PAL[i][0], true), l: sprite(PAL[i][0], 2) });
    }
    function total() { var s = 0; for (var i = 0; i < PAL.length; i++)s += PAL[i][2]; return s }
    function mk(rnd) {
      var ci = 0, r = rnd() * total();
      for (var i = 0; i < PAL.length; i++) { r -= PAL[i][2]; if (r <= 0) { ci = i; break } }
      return {
        ci: ci,
        u: rnd() * 2 - 1,        /* stable position along a formation */
        r1: rnd(), r2: rnd(), r3: rnd(),
        ph: rnd() * 6.283,
        s: .8 + rnd() * 1.5,     /* base size factor */
        stag: rnd() * .4,        /* morph departure delay */
        x: rnd() * W, y: rnd() * H, vx: 0, vy: 0,
        b: 0, dz: 0
      };
    }

    /* formations: [x, y, depth] - depth fades and shrinks the far side.
       The hero ribbon is two silk strands (a main wave plus a higher
       echo) so the band reads across the whole hero, above and around
       the phone fan. */
    function shRibbon(p) {
      var e = p.r3 > .8;
      var wv = Math.sin(p.u * 2.4 + t * .5 + (e ? 1.2 : 0));
      return [
        (p.u * .5 + .5) * W,
        H * (e ? .26 : .46) + wv * H * (e ? .1 : .15) + Math.cos(p.u * 5.3 - t * .36) * H * .03 + p.r1 * 9 - 4.5,
        wv * .5
      ];
    }
    function shHelix(p) {
      /* a full-bleed rotating cylinder: the strands sweep across the
         whole section, depth-scaled, so the formation reads through the
         page gutters and the gaps between the stacking panels */
      var v = p.u * .5 + .5;
      var th = v * 12.5 + t * .55 + (p.r3 > .5 ? 3.1416 : 0);
      return [W * .5 + Math.cos(th) * W * .58, H * (.06 + v * .88), Math.sin(th)];
    }
    function shDisc(p) {
      var ang = p.r1 * 6.283 + t * .07;
      var rad = Math.sqrt(p.r2);
      return [W * .5 + Math.cos(ang) * rad * W * .5, H * .34 + Math.sin(ang) * rad * H * .12, Math.sin(ang) * .6];
    }
    function shDust(p) {
      return [
        (p.r1 * .92 + .04) * W + Math.sin(t * .3 + p.ph) * 26,
        (p.r2 * .88 + .06) * H + Math.cos(t * .22 + p.ph) * 22,
        0
      ];
    }
    var SH = [shRibbon, shHelix, shDisc, shDust];

    function anchors() {
      function top(id) { var el = document.getElementById(id); return el ? el.offsetTop : 0 }
      /* each shape settles by the time its section's heading is a
         quarter of the viewport from the top */
      A[1] = Math.max(H * .3, top('features') - H * .25);
      A[2] = Math.max(A[1] + H, top('screens') - H * .25);
      A[3] = Math.max(A[2] + H, top('install') - H * .25);
    }
    function sceneF(sy) {
      /* continuous morph index: shape k is stable while its section is
         on stage; the morph to shape k+1 runs only across the approach
         window (the last 70% of viewport before the next anchor) */
      var f = 0;
      for (var i = 3; i >= 1; i--) { if (sy >= A[i]) { f = i; break } }
      var k = Math.min(2, f), GAP = H * .7;
      var m = clamp((sy - (A[k + 1] - GAP)) / GAP, 0, 1);
      return k + m;
    }
    /* pseudo-curl flow: two cheap trig fields give an organic drift */
    function flowX(x, y) { return Math.sin(y * .012 + t * .6) * Math.cos(x * .009 - t * .37) }
    function flowY(x, y) { return Math.cos(x * .013 - t * .46) * Math.sin(y * .009 + t * .53) }

    function frame(now) {
      requestAnimationFrame(frame);
      var d = Math.min(64, now - last) / 16.667; last = now; t = now / 1000;
      if (d <= 0) return;
      var F = sceneF(window.scrollY || 0);
      var k = Math.min(2, Math.floor(F)), m = F - k;
      ptr.x += (ptr.tx - ptr.x) * .16 * d;
      ptr.y += (ptr.ty - ptr.y) * .16 * d;
      ctx.clearRect(0, 0, W, H);
      ctx.globalCompositeOperation = glow ? 'lighter' : 'source-over';
      /* the cursor is a lens: a soft glow with a tighter, brighter core
         rides under the pointer so the defocus zone reads as attached
         to it, with blurred dots drifting around the rim */
      if (ptr.on) {
        ctx.globalAlpha = glow ? .5 : .32;
        var aur = 260;
        ctx.drawImage(SPR[0].l, ptr.x - aur / 2, ptr.y - aur / 2, aur, aur);
        ctx.globalAlpha = 1;
      }
      for (var i = 0; i < P.length; i++) {
        var p = P[i];
        var pe = clamp((m - p.stag) / .6, 0, 1);
        pe = pe * pe * (3 - 2 * pe);
        var a = SH[k](p), b = SH[k + 1](p);
        var tx = a[0] + (b[0] - a[0]) * pe, ty = a[1] + (b[1] - a[1]) * pe;
        p.dz = a[2] + (b[2] - a[2]) * pe;
        var vx = flowX(p.x, p.y), vy = flowY(p.x, p.y);
        p.vx = (p.vx + ((tx - p.x) * .07 + vx * .016) * d) * (1 - .055 * d);
        p.vy = (p.vy + ((ty - p.y) * .07 + vy * .016) * d) * (1 - .055 * d);
        if (ptr.on) {
          var dx = p.x - ptr.x, dy = p.y - ptr.y;
          var ds = Math.sqrt(dx * dx + dy * dy);
          if (ds < 150) {
            var f = 1 - ds / 150;
            f = f * f * (3 - 2 * f);
            var inv = 1 / (ds || 1);
            p.vx += dx * inv * f * .8 * d;
            p.vy += dy * inv * f * .8 * d;
            p.b = Math.min(1, p.b + f * .7 * d);
          }
        }
        p.b *= Math.max(0, 1 - .045 * d);
        p.x += p.vx * d; p.y += p.vy * d;

        var tr = Math.sin(pe * 3.1416);              /* defocus mid-morph */
        var soft = Math.min(1.4, p.b + tr * .85);
        var g = (p.dz + 1) * .5;
        var tw = .9 + .1 * Math.sin(t * 1.4 + p.ph * 7);
        var base = (p.s * 4.6 + 2.6) * (glow ? 1 : 1.35) * (.8 + .38 * g);
        var A0 = PAL[p.ci][1] * tw * (.6 + .45 * g);
        if (soft > .05) {
          var bs = base * (2.2 + soft * 2.6);
          ctx.globalAlpha = Math.min(.95, A0 * (.75 + .6 * soft)) * Math.min(1, soft);
          ctx.drawImage(SPR[p.ci].f, p.x - bs / 2, p.y - bs / 2, bs, bs);
        }
        ctx.globalAlpha = A0 * (1 - Math.min(1, soft) * .6);
        if (ctx.globalAlpha > .01) ctx.drawImage(SPR[p.ci].s, p.x - base / 2, p.y - base / 2, base, base);
      }
      ctx.globalAlpha = 1;
    }

    function size() {
      var oW = W, oH = H;
      /* measure the canvas element itself: it is position:fixed inset:0,
         so this stays right even when window.innerWidth briefly reports
         a pre-viewport-meta value on mobile browsers */
      var r = c.getBoundingClientRect();
      W = Math.round(r.width); H = Math.round(r.height);
      if (W < 2 || H < 2) { W = window.innerWidth; H = window.innerHeight }
      c.width = Math.round(W * Math.min(2, window.devicePixelRatio || 1));
      c.height = Math.round(H * Math.min(2, window.devicePixelRatio || 1));
      ctx.setTransform(c.width / W, 0, 0, c.height / H, 0, 0);
      anchors();
      var want = coarse
        ? Math.round(Math.max(56, Math.min(96, W * H / 4200)))
        : Math.round(Math.min(240, Math.max(110, W * H / 5200)));
      while (P.length > want) P.pop();
      while (P.length < want) P.push(mk(Math.random));
      if (oW) { for (var j = 0; j < P.length; j++) { P[j].x *= W / oW; P[j].y *= H / oH } }
    }

    build();
    size();
    new MutationObserver(function () { build() }).observe(root, { attributes: true, attributeFilter: ['data-theme'] });
    window.addEventListener('resize', function () { size() }, { passive: true });
    if (window.visualViewport) window.visualViewport.addEventListener('resize', function () { size() }, { passive: true });
    window.addEventListener('load', function () { size(); anchors(); setTimeout(function () { anchors() }, 1500) });
    if (!coarse) {
      window.addEventListener('pointermove', function (e) {
        if (!ptr.on) { ptr.x = e.clientX; ptr.y = e.clientY; ptr.on = true }
        ptr.tx = e.clientX; ptr.ty = e.clientY;
      }, { passive: true });
      document.addEventListener('mouseleave', function () { ptr.on = false; ptr.tx = -9e3; ptr.ty = -9e3 });
    }
    requestAnimationFrame(function (n) { last = n; frame(n) });
  })();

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
  /* the hero phones are buttons: press dips one toward the glass, a click
     pops it toward the camera in 3D (scale + z-travel + a light pitch),
     and the fullscreen viewer rises in mid-pop so the two motions read
     as one handoff. Reduced motion skips straight to the viewer. */
  phs.forEach(function (p) {
    var shot = parseInt(p.dataset.shot, 10); if (isNaN(shot)) shot = 0;
    var busy = false;
    p.addEventListener('pointerdown', function () {
      if (!rm && !busy) p.classList.add('prs');
    });
    function unpress() { p.classList.remove('prs') }
    p.addEventListener('pointerup', unpress);
    p.addEventListener('pointercancel', unpress);
    p.addEventListener('pointerleave', unpress);
    p.addEventListener('click', function () {
      if (rm) { openViewer(shot); return }
      if (busy) return;
      busy = true; unpress();
      var t0 = performance.now(), D = 640, opened = false;
      (function anim(now) {
        var u = Math.min(1, (now - t0) / D);
        var k = Math.min(1, u < .4 ? u / .4 : 1 - (u - .4) / .6);
        var e = 1 - Math.pow(1 - k, 3);
        p.style.setProperty('--pk', (1 + .17 * e).toFixed(4));
        p.style.setProperty('--pz', Math.round(150 * e) + 'px');
        p.style.setProperty('--prx', (-8 * e).toFixed(2) + 'deg');
        if (!opened && u >= .34) { opened = true; openViewer(shot) }
        if (u < 1) requestAnimationFrame(anim);
        else {
          p.style.removeProperty('--pk');
          p.style.removeProperty('--pz');
          p.style.removeProperty('--prx');
          busy = false;
        }
      })(t0);
    });
  });
})();
