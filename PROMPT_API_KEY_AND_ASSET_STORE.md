# Prompt: API key support, asset fetching and a permanent asset store

Copy everything below the line into your AI coding agent, with the project source available. This expands and **supersedes Task 0 and Task 6** of `PROMPT_V2_FIXES_AND_CONTENT.md`. If you already did parts of those, finish only what is missing.

---

You are working on **BloxForge**, a private, personal-use Android app (Kotlin, Jetpack Compose, OpenGL ES 3.0) that loads Roblox places. Package `com.example.rbx`. Read `BLOXFORGE_V2_ANALYSIS.md` section 1d first.

## Goal

1. Let the user enter a Roblox **API key** (preferred) or cookie, and use the correct download endpoint for each.
2. Fetch **all assets a place needs** with one action, with clear progress and failure reasons.
3. **Keep every downloaded asset permanently on the device**, so it is never downloaded twice and is never lost by a cache clear.

## Hard constraints

- **Low-end phone.** Keep every change cheap in CPU, RAM and battery. **Do not over-engineer.** No new dependencies (OkHttp is already there). No background services or WorkManager unless a task below says so.
- Never log, print, or show an API key or cookie. Keep using the existing `CredentialCipher` encryption.
- Never send the key or cookie to anything except the Roblox endpoint it belongs to (see below).
- Everything must still work with no credentials, using local and stored assets only.
- Do file I/O and decoding off the GL and sim threads.
- Run `./gradlew :app:testDebugUnitTest` after each part if the environment allows, and say plainly if it does not. Add tests for each part.

## What is true in the code today (verify before changing)

- `PlaceRepository` stores an encrypted `robloxCookie` and `openCloudApiKey` and `BloxViewModel` passes them to `RbxAssetManager.configureAuth`. **No UI lets the user enter them.** The only text fields are library search, chat and in-game TextBoxes.
- `RbxAssetManager` has **three** separate download paths: `fetchFromAssetDeliverySingle`, `fetchFromPublicCdnWithRetry`/`fetchDirectCdnUrl`, and `fetchRawAssetBytes` (plus `prefetchBatchLocations` for batching). All use the legacy host `https://assetdelivery.roblox.com/v1/...` and send `x-api-key` to it.
- Downloaded raw bytes are already written to `filesDir/asset_cache/<id>.bin`, but `clearCache()` deletes **everything** in that folder. So the Library's "clear cache" destroys all downloaded assets.
- User imports live in `filesDir/local_assets/` (checked first), one file per import.
- `allowBackup="true"` with `backup_rules.xml` and `data_extraction_rules.xml`. Check that large asset folders are excluded.

## Part A: API key support

1. **Settings UI** (Library settings): a masked API key field (the recommended option), and under an "Advanced" section a masked cookie field with a short warning that a cookie gives full account access. Save and Clear buttons. Show only whether a value is set, never the value.
2. **`AssetDeliveryClient`** (new, small, in `engine/`): the single place that downloads an asset. Replace all three download paths with it. Auth modes, in priority order: API key, cookie, none.
   - **API key:** `GET https://apis.roblox.com/asset-delivery-api/v1/assetId/<id>` with header `x-api-key`. The response is JSON with a `location` URL. Download that URL with a **second plain request that carries no key and no cookie**.
   - **Cookie only:** keep the current legacy path (`https://assetdelivery.roblox.com/v1/asset/?id=<id>` with the `.ROBLOSECURITY` cookie). Do not send `x-api-key` to the legacy host.
   - **None:** do not start downloads. Show one banner ("No Roblox credentials: downloads will fail with 401. Add an API key in Settings.") and still load everything that is local or stored.
   - Keep both base URLs as `internal var` so tests can point at a mock server.
   - Reuse the existing failure classification and retry/backoff. Honour `Retry-After` on 429.
   - Map errors to short reasons shown in the miss summary: 401 "missing or invalid credentials", 403 "no permission or private asset", 404 "not found", 429 "rate limited (will retry)".
   - Check Roblox's current asset-delivery documentation for the exact API key permission and rate limits, and put the findings in a comment. Do not rely on the old `/v1/assets/batch` endpoint: treat batching as optional and never let a failed batch mark an asset as failed.
3. **Decal hop:** a texture id can return a small XML/rbxm wrapper that names the real image id (for example `...id=<digits>`). If downloaded bytes are such a wrapper, fetch that id once and store the image under the **original** id.
4. **"Test connection"** button: fetch one known public asset and show OK, 401, 403, 429 or network error in plain words.
5. Tests with a mock HTTP server: correct host and headers per mode, the two-step flow, no key sent to the CDN `location`, the Decal hop, and the no-credentials path making zero network calls.

## Part B: Permanent asset store

**Principle:** raw downloaded bytes are valuable and must never be lost or re-downloaded because of a decode problem, a cache clear, or low memory.

1. **Location:** `filesDir/asset_store/` (internal storage, not `cacheDir`, so Android never evicts it). Files are named `<id>.<ext>` where the extension is sniffed from the bytes (`mesh`, `png`, `jpg`, `ogg`, `mp3`, `wav`, `dds`, `rbxm`, else `bin`).
2. **One-time migration:** move existing `asset_cache/*.bin` into `asset_store/`. Resolution order becomes: `local_assets` (user imports) first, then `asset_store`, then the network.
3. **Atomic writes:** write to `<id>.tmp`, then rename. Ignore and delete leftover `.tmp` files at startup. Treat zero-byte files as missing.
4. **Decode is separate from storage.** Store the raw bytes first, then decode. A decode failure (including out-of-memory) never deletes the stored file and never triggers a re-download. Only a genuinely corrupt or unsupported file becomes a recorded failure.
5. **Cache clearing split.** Today `clearCache()` wipes downloads. Change it so the existing "Clear cache" action clears only in-memory caches, failure markers and the negative cache. Add a **separate** "Delete downloaded assets" action with a confirmation dialog that shows the size being deleted.
6. **Index:** build one `HashMap<id, File>` from a directory listing, once, instead of probing for a different file extension per asset (`resolveAssetById` currently does 7 `File.exists()` calls per asset). Update the map on each write and delete. Do not add a database.
7. **Space and visibility:** check free space with `StatFs` before a bulk download and stop with a clear message below a safe minimum (for example 300 MB). Show "Stored assets: N files, X MB" in settings.
8. **Backup:** make sure both `backup_rules.xml` and `data_extraction_rules.xml` exclude `asset_store/` (and `content.zip` if present).
9. **Bulk import of manually downloaded files:** an "Import assets (zip)" action. The user picks one zip of files named `<assetId>.<ext>` (made by `download_assets.py`). Stream-extract on a background thread with progress and Cancel into `local_assets/`. Protect against zip-slip: ignore directories, flatten names, allow only `[0-9A-Za-z._-]`. After import, clear failure markers and in-memory entries for those ids (as `importLocalAsset` already does).
10. **Optional, do last:** "Export stored assets" as a stored (uncompressed) zip through the Storage Access Framework, so the store survives an uninstall and can move between devices.
11. Tests: migration, atomic write (simulated crash leaves no half file), decode failure keeps the file, "Clear cache" keeps the store, zip-slip rejection, bulk import.

## Part C: "Download all assets for this place"

1. On each place (Library card or the launch screen), show: **assets needed N, stored S, missing M**. Compute this from the existing `buildPrioritizedAssetQueue(place)` and the store index. Include ids found in script text if the queue already handles them.
2. A **"Download missing assets"** button that runs a cancellable, resumable job: skip ids already stored or already known as permanent failures, use the existing priority order, and use the concurrency chosen for the device (2 on low-RAM phones, up to 4 otherwise). Show progress and let the user keep playing while it runs. Assets appear as they become ready through the existing `onAssetReady` callback.
3. **Resumable:** because everything lands in the store, stopping the app and starting the job again continues where it left off.
4. **Failure report:** a summary by reason (for example "27 failed: 22 private/403, 5 not found"), plus a "Copy failed ids" action so the user can fetch them another way.
5. Options in settings: **"Auto-download missing assets on launch"** (default on only when credentials exist) and **"Wi-Fi only"** (default on, using `ConnectivityManager`; when the network is metered, wait or ask).
6. Keep it a foreground job: if the app leaves the foreground the job pauses and resumes next time. Do not add a service.
7. Tests: the counts (needed, stored, missing), skipping stored ids, resuming after cancel, and the no-credentials path.

## Deliverables

For each part: files changed, a short summary, tests added, and the test result (or a plain statement that tests could not be run). End with anything you could not verify (for example behaviour against the live Roblox servers) and anything you chose not to do because it would hurt low-end performance.

## Out of scope

A database, a background service, a custom CDN or proxy, re-encoding or compressing stored files, prefetching assets for places the user has not opened, or any feature that raises memory use without a measured benefit.
