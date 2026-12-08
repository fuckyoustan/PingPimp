// @ts-check
import { defineConfig } from 'astro/config';

// PingPimp marketing site - static, zero client framework.
//
// `site` is the GitHub Pages project page, so canonical and Open Graph URLs
// come out absolute. `base: './'` keeps every generated URL relative, so the
// same build works at the Pages project path, at a domain root, or locally.
// Change `site` (and add a public/CNAME) if the site moves to a custom
// domain. Styles are inlined into the page, like the original single-file
// design.
export default defineConfig({
  site: 'https://fuckyoustan.github.io/PingPimp/',
  base: './',
  output: 'static',
  compressHTML: true,
  build: {
    inlineStylesheets: 'always',
  },
});
