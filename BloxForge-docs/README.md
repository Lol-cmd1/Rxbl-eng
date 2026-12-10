# BloxForge docs bundle

Read in this order (if you are an AI agent, read all of them before changing code):

1. `BLOXFORGE_PROJECT_OVERVIEW.md`: what the project is and how it is built
2. `MAP_SCAN_FINDINGS.md`: verified gaps found by scanning the two real maps (overrides priorities in the guide)
3. `BLOXFORGE_FIX_GUIDE.md`: phased plan to fix the project
4. `scan_report.md`: raw scanner output for both maps
5. `rbx_scan.py`: the scanner (pure Python 3, no dependencies)

Re-run the scanner after each fix to track progress:

    python3 rbx_scan.py <path>/app/src/main/java/com/example/rbx <out_dir> "<map1>.rbxl" "<map2>.rbxl"

All findings come from reading the code and scanning the maps. Nothing was compiled or run on a device.
