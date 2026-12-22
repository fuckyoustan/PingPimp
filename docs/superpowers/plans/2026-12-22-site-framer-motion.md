# PingPimp Website Framer Motion Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Make Framer Motion the sole animation system for the PingPimp Astro website while preserving its layout, interactions, accessibility, and visual identity.

**Architecture:** Add Astro's React integration and migrate animation-bearing regions to hydrated React components, keeping content static/server-rendered and retaining the existing CSS design system. Framer Motion owns scroll, stagger, hover/press, hero, carousel/viewer, accordion, and 404 motion; reduced-motion users get static or immediate states.

**Tech Stack:** Astro 7, React, `@astrojs/react`, `framer-motion`, Playwright, Node test runner.

**Spec:** `docs/superpowers/specs/2026-12-22-site-framer-motion-design.md`

## Global Constraints

- Preserve the existing Material 3 Expressive design, content, responsive layout, and accessible behavior.
- All website animation behavior must use Framer Motion; CSS may provide static styles but must not keep parallel keyframes/transitions or custom animation loops.
- Respect `prefers-reduced-motion`; remove the perpetual 404 blob animation in favor of a finite entrance.
- Keep native semantic controls, SSR output, keyboard operation, and no-JavaScript content/navigation fallbacks.
- Use Framer Motion React islands so unrelated static page content does not require client hydration.

## Review Focus

- Reduced-motion preference: animated regions render directly to final state; test in browser with `reducedMotion: 'reduce'`.
- JavaScript disabled: content and mobile navigation remain available; test with Playwright `javaScriptEnabled: false`.
- Focus moving out of the carousel viewport: keyboard focus remains within the carousel and arrows/Home/End still work; retain and extend the existing regression.
- Dialog open/close and Escape: viewer remains modal, returns focus appropriately, and motion does not block close; add browser assertions.
- Mobile viewport and touch interaction: no horizontal page overflow and controls remain tappable; test at 390px viewport.

---

### Task 1: React Integration and Motion Test Baseline

**Files:**
- Modify: `site/package.json`, `site/package-lock.json`, `site/astro.config.mjs`
- Test: `site/tests/build.test.mjs`, `site/tests/browser/interactions.test.mjs`

**Interfaces:**
- Produces: Astro React integration configured; React/Framer Motion imports usable from Astro React components.

- [ ] **Step 1: Add failing build assertions** that the built HTML contains a server-rendered marker from a minimal React component and that a motion-enabled element hydrates without a console error.
- [ ] **Step 2: Run `npm test` from `site/`** and confirm the new assertions fail before integration.
- [ ] **Step 3: Install/configure** `framer-motion`, `@astrojs/react`, `react`, and `react-dom`; register the integration in `site/astro.config.mjs`.
- [ ] **Step 4: Add the smallest React motion smoke component** under `site/src/components/` and render it in an Astro fixture/component with `client:load`.
- [ ] **Step 5: Run `npm test` from `site/`**; expect build and smoke assertions to pass.

### Task 2: Scroll Reveals, Stagger, and Hover/Press Primitives

**Files:**
- Create: `site/src/components/MotionPrimitives.jsx`
- Modify: `site/src/components/Specs.astro`, `Features.astro`, `Install.astro`, `Cta.astro`, `Footer.astro`, `Header.astro`, `site/src/styles/global.css`
- Test: `site/tests/browser/interactions.test.mjs`

**Interfaces:**
- Consumes: React integration from Task 1.
- Produces: reusable reveal/stagger and interactive-motion wrappers with reduced-motion-aware defaults; Astro sections keep SSR markup and no-JS visibility.

- [ ] **Step 1: Add browser regressions** asserting below-fold content is initially visible without JS, reveals when scrolled into view with motion enabled, and interactive controls retain their accessible labels and actions.
- [ ] **Step 2: Run `npm run test:browser` from `site/`** and confirm the new motion assertions fail.
- [ ] **Step 3: Implement** `Reveal`, `Stagger`, and `MotionLink`/`MotionButton` wrappers in `MotionPrimitives.jsx` using Framer Motion `whileInView`/variants and hover/tap props; bypass movement when reduced motion is requested.
- [ ] **Step 4: Apply wrappers** to section entrances, grouped specs/steps/feature items, and interactive links/buttons; remove `.rv` reveal CSS and IntersectionObserver reveal code from `main.js`.
- [ ] **Step 5: Run the browser suite** and verify reveal/stagger, hover/press semantics, and JavaScript-disabled visibility.

### Task 3: Hero Motion and Pointer/Scroll Effects

**Files:**
- Create: `site/src/components/HeroMotion.jsx`
- Modify: `site/src/components/Hero.astro`, `site/src/scripts/main.js`
- Test: `site/tests/browser/interactions.test.mjs`

**Interfaces:**
- Consumes: motion primitives from Task 2.
- Produces: Framer Motion hero title entrance, staggered screenshot fan entrance, 3D screenshot pop/settle, and scroll/pointer transforms with reduced-motion fallback.

- [ ] **Step 1: Add browser tests** for hero pop/settle, Escape/outside-click settlement, accessible `aria-pressed`, and no transforms under reduced motion; confirm failure.
- [ ] **Step 2: Implement** a React `HeroMotion` component using `motion` elements, `useScroll`/`useTransform` or pointer motion values, and finite variants for title and phone entrances.
- [ ] **Step 3: Keep fan fitting and non-animation layout measurement** only if still needed; remove custom lerp animation engine, hand-written pop RAF, and hero animation keyframes/transitions.
- [ ] **Step 4: Run browser tests** at desktop and 390px/mobile sizes; expect interactions and motion preference assertions to pass.

### Task 4: Screenshot Carousel and Viewer

**Files:**
- Create: `site/src/components/ScreensMotion.jsx`
- Modify: `site/src/components/Screens.astro`, `site/src/components/Viewer.astro`, `site/src/pages/index.astro`, `site/src/scripts/main.js`
- Test: `site/tests/browser/interactions.test.mjs`

**Interfaces:**
- Consumes: motion primitives and React integration.
- Produces: React-owned carousel layout/transition and modal viewer using Framer Motion while retaining screenshot data, labels, counts, drag, keyboard, focus, and close behavior.

- [ ] **Step 1: Add browser tests** for previous/next, Arrow/Home/End, swipe/drag, opening and closing the viewer (including Escape), focus behavior, and reduced motion; confirm at least one new behavior assertion fails.
- [ ] **Step 2: Implement** carousel and viewer state in `ScreensMotion.jsx`; use Framer Motion for item layout/hover/press, dialog entrance/exit, thumbnail selection, and image changes.
- [ ] **Step 3: Preserve** native `dialog` semantics or an equivalently accessible modal, focus management, `aria-live` counts, inert/offscreen behavior, touch gestures, and server-rendered fallback content.
- [ ] **Step 4: Remove** old carousel transition CSS, viewer keyframes, and related imperative DOM animation/state code from `main.js`.
- [ ] **Step 5: Run browser tests** with normal and reduced motion; expect keyboard focus to remain in the carousel and dialog close to work.

### Task 5: FAQ, Header, and 404 Motion Cleanup

**Files:**
- Create/modify: `site/src/components/FaqMotion.jsx`, `site/src/components/Faq.astro`, `site/src/components/Header.astro`, `site/src/pages/404.astro`, `site/src/styles/global.css`
- Test: `site/tests/browser/interactions.test.mjs`

**Interfaces:**
- Consumes: motion primitives from Task 2.
- Produces: Framer Motion expansion/indicator transitions for FAQ, hover states for header controls, and a finite 404 entrance without endless motion.

- [ ] **Step 1: Add browser tests** for FAQ disclosure, menu open/close and Escape, and 404 reduced-motion behavior; confirm the new assertions fail.
- [ ] **Step 2: Implement** motion through Framer Motion while retaining native summary/details or equivalent button semantics and all current menu behavior.
- [ ] **Step 3: Remove** remaining animation/transition declarations from shared and component styles, including the 404 infinite blob keyframes; keep static focus, hover, color, and layout styles.
- [ ] **Step 4: Run `npm run test:browser`** and verify FAQ, mobile menu, 404, focus, and reduced-motion behavior.

### Task 6: Whole-Site Animation Audit and Verification

**Files:**
- Modify: `site/README.md` only if workflow/framework description needs updating
- Test: `site/tests/build.test.mjs`, `site/tests/browser/interactions.test.mjs`

- [ ] **Step 1: Add a source/build regression** that detects remaining CSS `@keyframes`, animation declarations, and non-color CSS transitions in site-owned source (allow documented static/functional exceptions only if not motion behavior).
- [ ] **Step 2: Run** `npm test` from `site/`; expect the audit to expose any missed animation mechanisms.
- [ ] **Step 3: Replace any remaining animation behavior** with Framer Motion and adjust only test allowlists for non-motion behavior that is explicitly justified.
- [ ] **Step 4: Run** `npm test` and `npm run test:browser` from `site/`; both must pass.
- [ ] **Step 5: Inspect at desktop/mobile, light/dark, and reduced-motion settings**; verify no horizontal overflow, visible keyboard focus, and no browser console errors.

