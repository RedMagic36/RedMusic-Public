// Builds both browsers' extensions for the site's Extension page, then zips
// them (publish-to-site.mjs). BITCHORD_SITE_BUILD=1 leaves the Vite dev server
// out of SITE_ORIGINS (site.config.ts): a zip people install must not answer a
// page on localhost. Set here rather than in the npm script, where the
// `NAME=value cmd` form doesn't work on Windows.
//
//   corepack pnpm --dir web/extension package

import { execSync } from 'node:child_process';

const env = { ...process.env, BITCHORD_SITE_BUILD: '1' };
for (const command of ['wxt build', 'wxt build -b firefox']) {
  execSync(command, { stdio: 'inherit', env });
}
await import('./publish-to-site.mjs');
