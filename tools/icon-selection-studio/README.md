# GuTube Interactive Icon Selection Studio

Standalone browser-based review and selection workspace for auditing and choosing replacements across all 340 inventoried GuTube Video & GuTube Music icon entries (`318` unique visual designs, `750` usage instances).

## Running Locally

From the repository root:

```powershell
python tools/icon-selection-studio/server.py
```

Then open: `http://127.0.0.1:4173/`

## Files & Persistence

- `index.html`, `styles.css`, `app.js` — Studio UI and interactive review/selection logic
- `server.py` — Zero-dependency Python local server (read-only Android asset proxy, SVG/raster upload validator, atomic JSON persistence)
- `build_studio_data.py` — Regenerates `data/studio-inventory.json` and `data/phosphor-catalog.json` from the read-only inventory CSVs
- `libraries/phosphor/` — MIT-licensed `@phosphor-icons/core` v2.1.1 SVGs (`thin`, `light`, `regular`, `bold`, `fill`, `duotone`)
- `custom-assets/` — Uploaded custom SVG/PNG/WebP/JPG icons stored by SHA-256 hash
- `icon-selection-data.json` — Saved user decisions (`schemaVersion: 1`)

## Sizing Normalization Tokens

| Token | Logical Canvas | Intended Context |
|---|---|---|
| `ICON_XS` | `16dp`–`18dp` | Inline badges (`ic_badge_*`), chapter chevrons, compact indicators |
| `ICON_SM` | `20dp` | Chip icons, secondary metadata actions |
| `ICON_MD` | `24dp` | Standard toolbar, navigation, menu, and action icons |
| `ICON_LG` | `36dp`–`40dp` | Primary transport / player controls inside `40dp`–`44dp` containers (`48dp` via `TouchDelegateGroup`) |
| `ICON_XL` | `48dp`–`72dp` | Prominent hero / empty-state / center play-pause controls |
| `ICON_SPECIAL` | Preserved | Animated vectors (`avd_*`), selectors, adaptive launcher icons, Canvas widgets, Lottie JSON |
