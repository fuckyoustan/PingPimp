# PingPimp site

The PingPimp marketing site, rebuilt with [Astro](https://astro.build). Zero
client-side framework: Astro renders plain HTML/CSS/JS at build time, which
keeps the original single-file feel while splitting the source into
components.

## Structure

```
site/
├── astro.config.mjs        # site + base URL, styles inlined like the original
├── public/                 # copied to dist/ as-is
│   ├── img/                # app screenshots (lossless WebP)
│   ├── b64/                # favicon set as base64 sidecars, decoded at build
│   ├── favicon.ico         # the app icon, 16/32/48
│   ├── icon-192.png        # the app icon, 192x192
│   ├── apple-touch-icon.png# the app icon, 180x180
│   ├── og.png              # Open Graph card (1200x630)
│   └── robots.txt
└── src/
    ├── data/site.js        # single source of truth for all copy and links
    ├── styles/global.css   # design tokens (light/dark) + shared utilities
    ├── scripts/main.js     # theme, parallax, carousel, viewer, hero popup
    ├── layouts/Layout.astro
    ├── components/         # Header, Hero, Specs, Features, Screens,
    │                       # Viewer, Install, Faq, Cta, Footer
    └── pages/              # index.astro, 404.astro
```

## Workflow

```bash
cd site
npm ci
npm run dev       # local dev server
npm run build     # static build into dist/
npm run preview   # serve the build locally
npm test          # build, routing, icon and SVG dependency regressions
npx playwright install chromium
npm run test:browser # browser interaction and accessibility regressions
```

Browser tests use Playwright's Chromium by default. Set
`PLAYWRIGHT_CHROMIUM_EXECUTABLE_PATH` to use an installed Chromium browser.
The `css-what` override supplies the patched SVG selector parser used by
Astro/SVGO; the SVG tests exercise compatibility with SVGO's style handling.

## Editing content

Almost all text (nav labels, hero copy, spec facts, feature panels, FAQ
entries, links) lives in `src/data/site.js`. Change it there and every
component picks it up.

## Screenshots

`public/img/s1..s6.webp` are lossless WebP versions of the app screenshots
in the repository root `screenshot/` folder (same pixels, roughly half the
bytes). The mapping is:

| site file      | screenshot/ |
| -------------- | ----------- |
| `img/s1.webp`  | `1.png`     |
| `img/s2.webp`  | `2.png`     |
| `img/s3.webp`  | `4.png`     |
| `img/s4.webp`  | `5.png`     |
| `img/s5.webp`  | `6.png`     |
| `img/s6.webp`  | `3.png`     |

When the app screenshots change, re-export the PNGs into `screenshot/`
and regenerate the WebP files (for example with
`cwebp -lossless screenshot/1.png -o public/img/s1.webp`), then update the
`shots` list in `src/data/site.js` if labels or order changed.

## Site icon

The favicon set (`favicon.ico`, `icon-192.png`, `apple-touch-icon.png`) is
the flattened PingPimp app icon. The binaries are committed as base64
sidecars in `public/b64/` and materialized by
`site/scripts/decode_icons.py` during the CI build (the workflow runs it
right after checkout, before `npm run build`). Local `npm run build` also
materializes these files in `dist/` and removes the copied sidecars from
the output, without changing the tracked files in `public/b64/`.

To swap the icon, replace the sidecars, for example:

```bash
base64 icon-192.png | fold -w 76 > site/public/b64/icon-192.png.b64
```

Update `b64/manifest.json` only if the file names change.

## Deploying

GitHub Pages deploys automatically: the `Site` workflow
(`.github/workflows/site.yml` at the repo root) builds this directory and
publishes it on every push to `main` that touches `site/**` or
`screenshot/**`. The URL is printed by the workflow job.

To serve the site from a custom domain instead, change `site` and `base`
in `astro.config.mjs` and add a `CNAME` file in `public/`.

## Design notes

Material 3 Expressive, ported from the v2 single-file design: tonal teal
primary with one warm tertiary for the Merge moment, Outfit display + Lato
body, shape-morphing pill buttons, 48px section radii, and the morphing blob
motif. Light/dark tokens mirror `tokens.json` / `tokens-dark.json` (kept in
`public/` history of the v2 drop) and all 14 contrast pairs pass AA.

The background is deliberately quiet: no particle canvas, no running-text
ticker. The hero screenshot fan pops each phone out in 3D on click (tap
again, tap elsewhere or press Escape to settle it back) and never opens the
fullscreen viewer - full-size screenshots open only from the Screens
carousel.
