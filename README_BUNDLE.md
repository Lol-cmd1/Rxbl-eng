# BloxForge bundle (v2)

Recommended reading order for an AI coding agent:

1. `BLOXFORGE_V2_ANALYSIS.md` — current findings from the Dec 10 build, including visual fidelity, crash risks, and low-end performance priorities.
2. `PROMPT_API_KEY_AND_ASSET_STORE.md` — API-key/cookie support, downloading all assets for a place, and the permanent on-device asset store. This expands and supersedes Tasks 0 and 6 in the next prompt.
3. `PROMPT_V2_FIXES_AND_CONTENT.md` — remaining fixes, Roblox content-folder import, avatar meshes, and the low-end profile.
4. `MAP_SCAN_FINDINGS.md` — prioritized compatibility gaps found in the two bundled maps. `scan_report.md` contains the detailed raw scan output; `rbx_scan.py` is the scanner.
5. `asset_download/` — the manual asset downloader and the two maps' asset-ID lists.

The analysis and scan findings are based on static code inspection and map scanning. The bundle does not claim that the app was compiled or tested on a device.
