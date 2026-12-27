// @ts-check
import { defineConfig } from 'astro/config';
import react from '@astrojs/react';

// PingPimp marketing site - static-first, with React islands for motion.
//
// `site` is the GitHub Pages project page, so canonical and Open Graph URLs
// come out absolute. Assets use relative URLs in the page, so the static
// output works at the Pages project path or at a domain root. Astro's base
// must be a URL pathname; './' becomes /./ and breaks dev/preview routing.
// Set SITE_URL at build time to point this source at another origin (for
// example a dedicated pingpimp.github.io repo) without editing this file;
// add a public/CNAME when moving to a custom domain. Styles are inlined
// into the page, like the original single-file design.
export default defineConfig({
  integrations: [react()],
  site: process.env.SITE_URL || 'https://fuckyoustan.github.io/PingPimp/',
  base: '/',
  output: 'static',
  compressHTML: true,
  build: {
    inlineStylesheets: 'always',
  },
});
