# SamPlay Playlist Upload

This Cloudflare Worker serves the upload form and relays encrypted playlists. The Android TV generates a session key and registers its MAC-style address with the site. The form sends a playlist only after the user enters the TV's one-time code.

Run `mkdir -p dist/server && node scripts/build.mjs` to build the Worker at `dist/server/index.js`. Bind a D1 database as `DB` in `wrangler.jsonc`, apply `drizzle/0000_pairing_sessions.sql` (`wrangler d1 execute samplay-pairing --remote --file=drizzle/0000_pairing_sessions.sql`), and deploy with `wrangler deploy`. Serve the Worker over HTTPS for browser encryption. When building SamPlay for another deployment, set `-PsignalroomPairingSite=https://your-upload-site.example`.
