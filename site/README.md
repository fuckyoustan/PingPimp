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
│   ├── favicon.svg
│   ├── og.png              # Open Graph card (1200x630)
│   └── robots.txt
└── src/
    ├── data/site.js        # single source of truth for all copy and links
    ├── styles/global.css   # design tokens (light/dark) + shared utilities
    ├── scripts/main.js     # theme, parallax, carousel, viewer interactions
    ├── layouts/Layout.astro
    ├── components/         # Header, Hero, Specs, Ticker, Features, Screens,
    │                       # Viewer, Install, Faq, Cta, Footer
    └── pages/              # index.astro, 404.astro
```

## Workflow

```bash
cd site
npm install
npm run dev       # local dev server
npm run build     # static build into dist/
npm run preview   # serve the build locally
```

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
