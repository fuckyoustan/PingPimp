# PingPimp site Framer Motion design

## Intent

Use Framer Motion for all website animation while preserving the current
Astro-rendered static site, visual language, content, and existing interactions.
Scroll reveals and staggered arrivals guide attention; hover/press transitions
make interactive affordances feel responsive. Respect `prefers-reduced-motion`.

## Goals

- Add Framer Motion with the Astro React integration and use hydrated React
  islands for animated/interactive areas.
- Replace CSS keyframe/transition animation and custom JS animation loops with
  Framer Motion: scroll reveals, staggered content, interactive hover/press,
  hero motion, screenshot carousel/viewer, FAQ, and the 404 entrance.
- Preserve SSR content, keyboard behavior, responsive layout, and non-motion
  functionality. Keep the existing M3 Expressive palette, typography, and
  composition.
- Ensure reduced-motion users receive no non-essential movement.

## Non-goals

- Redesigning content, colors, typography, or page layout.
- Adding unrelated features or changing site copy.
- Keeping perpetual decorative animation (the 404 blob becomes a short entry
  motion rather than an endless loop).

## Approaches

1. **React islands for motion-bearing components (chosen):** add `@astrojs/react`,
   React, and Framer Motion; migrate motion-bearing/interactive sections into
   hydrated React components while keeping Astro static content and data where
   practical. This limits hydration to areas that need animation and preserves
   the current site architecture.
2. Convert the whole site to one hydrated React application. This simplifies
   motion ownership but increases client hydration and expands migration scope.
3. Keep Astro/CSS and add Framer Motion to a small decorative island. This is
   rejected because it would leave most site animations outside Framer Motion.

## Constraints and implementation calls

- Framer Motion is React-based; installing it alone does not animate Astro
  components. Use Astro's React integration.
- Framer Motion owns animation behavior; CSS remains for static styling and
  reduced-motion fallback behavior, not parallel animation systems.
- Keep existing accessible names, native controls, keyboard interactions,
  modal semantics, reduced-motion support, and responsive sizing.
- Existing project direction is Material 3 Expressive, with ENERGY 3 / RHYTHM 3
  / MOTION 3. Preserve its identity; use motion to emphasize hierarchy rather
  than applying identical movement everywhere.

## Validation

Run site build and unit/build tests, then browser interaction/accessibility
tests. Verify scroll reveals/stagger, hover/press, hero, carousel, viewer, FAQ,
404, reduced motion, mobile layout, and keyboard operation.
