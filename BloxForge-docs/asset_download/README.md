# Manual asset download (PC)

Downloads the assets your two maps reference, so you can import them into BloxForge as local assets.

Files:
- `download_assets.py`: the downloader (Python 3, no dependencies)
- `map1_Hm_asset_ids.txt`: 516 unique ids (about 289 meshes, 146 textures, 38 audio, 10 animations, rest from scripts)
- `map2_some_game_asset_ids.txt`: 269 unique ids (about 162 meshes, 82 textures). 32 ids overlap with map 1.

Roblox requires authentication for asset downloads. Without credentials almost everything returns 401.

1. Create a Roblox Creator Hub API key (preferred), or use your `.ROBLOSECURITY` cookie. Treat the cookie like a password.
2. Run:

       export ROBLOX_API_KEY='<key>'          # or: export ROBLOSECURITY='<cookie>'
       python3 download_assets.py map1_Hm_asset_ids.txt map2_some_game_asset_ids.txt -o assets_out --zip

3. `assets_out/failed.tsv` lists what failed and why (401/403/404). Private or moderated assets cannot be downloaded unless you own them.
4. Import `assets_out.zip` into the app. This needs the bulk-import feature (Task 6 in `PROMPT_V2_FIXES_AND_CONTENT.md`); the app currently imports one file at a time.

The downloader follows Decal wrappers (a Decal id returns a small file naming the real image id) and saves the image under the original id.

Not tested against the live Roblox servers (the sandbox this was written in has no network). The file-type detection, Decal parsing, id-file parsing and endpoint selection were tested offline. Run it with a few ids first.
