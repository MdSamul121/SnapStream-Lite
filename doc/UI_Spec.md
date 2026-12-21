# UI Specification — SnapStream Lite ("Vivid Stream Utility")

## 1. Color Palette & Typography
Matches SnapStream's dark visual identity for OLED battery savings and modern aesthetics:

| Token | Hex | Usage |
| :--- | :--- | :--- |
| `bg_canvas` | `#0B0F19` | Main scaffold & screen background |
| `surface_1` | `#131B2E` | Cards, bottom navigation bar, list items |
| `surface_2` | `#1E293B` | Bottom sheets, dialogs, input fields |
| `primary_violet` | `#8B5CF6` | Primary CTA gradient start, active toggles |
| `primary_blue` | `#3B82F6` | Gradient mid-stop |
| `accent_cyan` | `#38BDF8` | Active icons, progress bars, thread badges |
| `text_primary` | `#F8FAFC` | Titles, primary labels |
| `text_secondary` | `#94A3B8` | Subtitles, file sizes, speeds |
| `amber_4k` | `#FBBF24` | `4K` / `2160p` quality badge |
| `emerald_audio` | `#10B981` | `MP3` / `M4A` audio badge |

---

## 2. Screen Layouts

### Screen 1: Home (`HomeFragment`)
- **Top Bar:** App logo (`SnapStream Lite`) + quick RAM/Speed status pill (optional) + Settings icon.
- **Hero Search / URL Card:**
  - Gradient border/background (`#4C1D95` -> `#1E3A8A`), rounded `16dp`.
  - Text input: *"Paste video link here..."* + **Paste** icon button + **Extract (Arrow)** CTA button.
- **Quick Platform Grid (2x4 or Horizontal Chips):**
  - YouTube, Facebook, TikTok, Instagram, Twitter/X, Vimeo, Dailymotion, Direct URL. Tapping opens the in-app Browser to that site.
- **Recent Extractions / Quick Tips:** Lightweight `RecyclerView` (max 5 items).

### Screen 2: Format & Thread Bottom Sheet (`FormatBottomSheetDialog`)
Triggered on URL paste or Share Intent from another app:
- **Header:** Thumbnail (`16:9` rounded `12dp`) + Video Title (2 lines max) + Duration badge.
- **Thread Selector Pill:**
  - Compact row: `Threads: [ - ]  4  [ + ]` (allows instant adjustment `1..16` before download starts).
- **Tabs:** `[ Video ]` | `[ Audio ]`
- **Format Grid/List:**
  - Cards showing Resolution (`1080p FHD`, `720p HD`, `4K UHD` with Amber badge, or `M4A/MP3` with Emerald badge) + Estimated File Size.
- **Primary Action:** Full-width gradient button `Download Now`.

### Screen 3: Downloads (`DownloadsFragment`)
- **Top Tabs:** `Active (N)` | `Completed`
- **Active Download Card:**
  - Thumbnail + Title + Quality badge (`1080p`) + **Thread Badge** (`4 Threads` in Cyan pill).
  - Live progress bar (`0–100%`), Speed (`4.8 MB/s`), Downloaded/Total (`24.5 MB / 68.0 MB`), ETA (`9s`).
  - Action buttons: Pause/Resume, Cancel.
- **Completed Card:**
  - Thumbnail + Title + File Size + Play button (opens `Media3 ExoPlayer`) + Share/Delete menu.

### Screen 4: Browser (`BrowserFragment`)
- Slim URL/Search bar at top + Back/Forward/Refresh.
- Full-height `WebView`.
- Floating Action Button (FAB) in `#8B5CF6 -> #38BDF8` gradient: pulses when a downloadable video stream is detected on the page.

### Screen 5: Settings (`SettingsFragment`)
- **Download Engine Section:**
  - **Download Threads Slider (`1` to `16`):** Live label showing e.g. *"4 Threads (Balanced)"* / *"8–16 Threads (Max Speed)"*.
  - **Max Concurrent Downloads (`1` to `5`).**
  - **Wi-Fi Only Toggle.**
  - **Auto-Mux HD Video+Audio Toggle.**
- **Storage & About:** Save Path, Clear Cache, App Version.
