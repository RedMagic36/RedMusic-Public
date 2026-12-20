/** The web player's production origin. */
export const PRODUCTION_ORIGIN = 'https://bitchord.in';

/** The same site at its Cloudflare Pages address (the production branch's deploy). */
const PAGES_ORIGIN = 'https://bitchord-8bw.pages.dev';

/** The Vite dev server (web/app/vite.config.ts pins the port). */
const DEV_ORIGIN = 'http://localhost:5173';

/** A build people install: a Web Store upload, or the zips the site offers. */
const INSTALLED_BUILD = process.env.BITCHORD_STORE_BUILD === '1' || process.env.BITCHORD_SITE_BUILD === '1';

/**
 * The web app origins this extension serves. Every message is checked against
 * this list, and it becomes externally_connectable (Chromium), the relay's
 * content-script matches (Firefox) and the DNR rules' initiatorDomains.
 *
 * bitchord.in and its pages.dev address always, and the dev server too except in a build people
 * install: a store build (BITCHORD_STORE_BUILD=1) or the site's own zips (BITCHORD_SITE_BUILD=1,
 * which `pnpm package` sets), so an installed extension never answers a page on localhost.
 * BITCHORD_SITE_ORIGINS (comma-separated) replaces the list. The first origin is the one the
 * popup and homepage_url link to.
 */
export const SITE_ORIGINS: string[] = (
  process.env.BITCHORD_SITE_ORIGINS ??
  [PRODUCTION_ORIGIN, PAGES_ORIGIN, ...(INSTALLED_BUILD ? [] : [DEV_ORIGIN])].join(',')
)
  .split(',')
  .map((o) => o.trim().replace(/\/+$/, ''))
  .filter(Boolean);

/**
 * Match patterns can't carry a port, so `http://localhost:5173` becomes
 * `http://localhost/*`. The exact origin, port included, is still enforced at
 * runtime against SITE_ORIGINS.
 */
export function matchPatternsFor(origins: string[]): string[] {
  return [...new Set(origins.map((o) => {
    const url = new URL(o);
    return `${url.protocol}//${url.hostname}/*`;
  }))];
}
