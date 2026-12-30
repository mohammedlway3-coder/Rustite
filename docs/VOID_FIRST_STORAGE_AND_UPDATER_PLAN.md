# Rustite Void-first architecture and storage plan

## Product direction

Rustite Void is the primary launch experience. The existing GeckoView browser becomes the secondary, conventional browser mode. This is a product-mode change, not a removal of the browser engine or its features.

This is an architecture and release plan, not a branch instruction. Start new work from the current `main` state; do not base changes on the historical `integration/geckoview-browser-shell` branch without first reconciling it with `main`. Keep the existing package ID, signing identity, Firebase configuration, and user-data stores.

## Current implementation status (December 30, 2026)

| Area | Current state |
|---|---|
| Launcher and lock gateway | The launcher aliases still target `.MainActivity`. `RustiteLaunchGate` now carries the process-local unlock grant, and external .void imports route through MainActivity's normal lock path. Void-first launcher cutover is not complete. |
| Void controls | Void now exposes direct Authenticator, Sentinel, and Storage & cache entries, plus Settings & updates and Open browser mode actions. Settings and updater surfaces still route through MainActivity, so the shared-controls phase is partial. |
| Updater | Signed update metadata, ABI-specific APK verification, RUSTDLT2 delta generation/verification, legacy RUSTDLT1 patch support, and full-APK fallback are present. Device-level update testing remains a release gate. |
| Storage policy | Implemented: ordinary website resources use the engine's standard cache, there is no custom cache quota or startup purge, and the user-triggered action clears website resource cache without clearing cookies or site databases. |
| Void archive | Encrypted .void import/export and bounded archive handling are implemented. Import cancellation cleanup and device-level round-trip testing remain under maintenance. |
| Browser mode | GeckoView remains the conventional browser engine; Void website cards use Android WebView. The two contexts retain separate website storage. |
| Release verification | CI covers native, Android, delta, and security checks. Tablet/device smoke tests and the final launcher cutover are still pending. |

The table is a source-tree status snapshot, not a claim that every feature has passed device testing. Update it when a phase changes state.

## Non-negotiable data safety

- Do not clear app data, uninstall the app, reset preferences, or recreate the Firebase account.
- Preserve the existing SharedPreferences keys, especially `void_board`, `void_nets`, browser session/tab state, bookmarks, history, downloads, account/sync settings, privacy settings, and developer preferences.
- Preserve persistable document URI grants used by Void image cards and notes.
- Never treat cookies, Web Storage, IndexedDB, website databases, bookmarks, downloads, notes, or workspace metadata as disposable cache.
- A cleaner must use an explicit allowlist of temporary/cache locations. It must never recursively delete app files or shared preferences.
- Make cleanup observable: show categories, bytes reclaimed, last run, and errors. Provide a manual preview/run before any scheduled automatic cleanup.
- Enforce storage budgets by evicting least-recently-used disposable cache, not user content. Never silently delete user-created content to satisfy a quota.

## Phase 0: Baseline and regression map

- Record current launcher aliases, lock-screen behavior, Void persistence, MainActivity-only features, updater behavior, and current CI status.
- Inventory all durable data stores and cache/temp directories.
- Add regression checks for workspace restore, image URI access, account state, downloads, browser tabs, bookmarks, history, and settings.
- Do not change the launcher until the Void entry path enforces the same app lock and critical app lifecycle behavior.

## Phase 1: Make Void the primary mode

- Add a safe entry/gateway path so the current browser lock is enforced before either mode opens.
- Point the enabled launcher alias at the Void-first entry path only after the lock path is verified.
- Keep MainActivity/GeckoView available through a clearly visible Browser mode action.
- Change Void's Browser action to explicitly launch MainActivity rather than merely finishing Void; this is required when Void is the root launcher activity.
- Provide an obvious route back to Void from the normal browser.
- Keep launcher icon/name aliases and private-mode behavior coherent.
- Do not delete or migrate the existing Void board keys during cutover.

## Phase 2: Bring essential controls into Void

- Expose settings, privacy controls, account/sync status, updater, downloads, and developer diagnostics from Void or a shared settings surface.
- Keep the normal browser's existing feature screens reachable until the shared surface is complete.
- Keep Google Lens and browser-only tab features in the secondary browser where appropriate; do not imply they exist in Void until implemented.
- Preserve Firebase Auth and Firestore behavior and do not move secrets into source.

## Phase 3: Updater hardening

- Keep ABI-specific APK selection and signed APK verification.
- Validate metadata schema, package ID, version code, ABI artifact, HTTPS URLs, and SHA-256 before download/install.
- Make downloads resumable/retryable where Android DownloadManager supports it; handle duplicate completion broadcasts and stale IDs.
- Ensure failed or superseded downloads and delta reconstruction files are cleaned up safely.
- Keep delta updates conditional on exact base version and checksum; always retain full-APK fallback.
- Verify stable signing certificate and in-place update over the installed app without clearing app data.
- Test update from both Void-first and conventional-browser entry paths.

## Phase 4: Crash and performance work

- Prioritize Void WebView lifecycle, renderer-process loss/recovery, card teardown/recreation, and persistence around activity recreation.
- Keep per-card website state isolated where possible and avoid reloading every card unnecessarily.
- Instrument navigation milestones (input accepted, request started, first response/commit, page finished) to distinguish search-provider latency from engine/UI delay.
- Keep cosmetic ad cleanup incremental and bounded; never repeatedly scan the full document on every mutation.
- Keep GeckoView recovery as a separate secondary-browser track.

## Phase 5: Storage policy

### Persistent data: account data and user data only
- Firebase identity and account/sync configuration.
- User preferences and privacy choices.
- Browser tabs/session metadata, bookmarks, history, and recently closed tabs.
- User-created Void boards, nets, notes, card layouts, pinned image references, and URI permission grants.
- User downloads and DownloadManager records.
- Website sign-in data and site storage (cookies, localStorage, IndexedDB, service-worker registrations, and website databases), because these may contain account sessions or user-created site data. Remove them only through an explicit user-requested site-data clear.

### Everything else: standard cache
- Website images, scripts, stylesheets, HTTP responses, and other regenerable page resources belong in the browser engine's normal cache.
- Regenerable previews and temporary working files belong in Android's standard cache directories.
- Do not copy ordinary browsing resources into SharedPreferences, Firestore, app databases, or permanent files.
- Do not create a second Rustite-specific cache store or sync ordinary cache contents to the cloud.

### Cache management
- Let Android and the browser engine manage ordinary cache eviction.
- Do not recursively scan caches or purge them during normal app startup.
- Do not impose arbitrary custom soft limits that clear the browser's resource cache during routine browsing.
- Keep an explicit, user-triggered "Clear website resource cache" action. It must clear regenerable resources only, never cookies, sign-ins, site databases, bookmarks, downloads, notes, or workspace metadata.
- Cache size reporting is informational. It must not trigger cleanup by itself.


## Phase 6: Release gates

- CI build and static checks pass.
- Existing install updates in place with the same signing key and package identity.
- Void opens as the launcher mode and restores existing workspace data.
- App lock works before Void and browser modes.
- MainActivity remains reachable and its tabs/bookmarks/history/downloads/settings remain intact.
- Firebase account and sync flows remain intact.
- Updater selects the correct ABI, validates checksums/signature, and has full-APK fallback.
- Storage cleaner demonstrably leaves durable data and website storage untouched.
- Device smoke test on the Samsung Galaxy Tab S7 FE / Android 14 before declaring the cutover complete.

## Current codebase observations

- Launcher aliases currently target `.MainActivity`.
- `VoidActivity` currently has `android:exported="false"` and is launched from MainActivity.
- Void persists board and nets in `rustite_settings` SharedPreferences keys `void_board` and `void_nets`.
- Void image cards store document content URIs and rely on persistable URI permissions.
- Void website cards use Android WebView and its own cookies/Web Storage/cache.
- MainActivity currently owns the browser lock gate, updater, downloads screen, account/settings surfaces, and GeckoView tabs.
- Void's Browser action now explicitly launches MainActivity with the browser-mode intent; it no longer relies on `finish()` to return to a presumed parent.
- Therefore, a direct launcher-alias flip is still not the release step by itself. The exported entry point must enforce the lock gateway, and all essential controls must remain reachable before the launcher mode is changed.
