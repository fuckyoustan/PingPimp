// @ts-check
import { defineConfig } from 'astro/config';
import react from '@astrojs/react';

// PingPimp marketing site - static-first, with React islands for motion.
//
// `site` is the GitHub Pages project page served from /PingPimp/, so
// canonical and Open Graph URLs come out absolute. `base` must match that
// project path: it prefixes the client-only island script URLs, and with
// `base: '/'` the deployed page fetches /_astro/... from the domain root
// (404) and renders blank. Astro's base must be a URL pathname; './' becomes
// /./ and breaks dev/preview routing. Change base to '/' when moving to a
// domain root or dedicated pingpimp.github.io repo. Set SITE_URL at build
// time to point this source at another origin without editing this file;
// add a public/CNAME when moving to a custom domain. Styles are inlined
// into the page, like the original single-file design.
export default defineConfig({
  integrations: [react()],
  site: process.env.SITE_URL || 'https://fuckyoustan.github.io/PingPimp/',
  base: '/PingPimp/',
  output: 'static',
  compressHTML: true,
  build: {
    inlineStylesheets: 'always',
  },
});
