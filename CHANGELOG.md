# Changelog

Versions follow the Bedrock mod: a hotfix adds 1 to the last number.

## 1.14.3
- Import Songs and the Font button now read the phone folder Download/LeviTunes (the old file picker does not exist on Android).

## 1.14.2
- New "Font" option in Settings: copy .ttf or .otf files into levitunes/fonts and press the button to cycle through them (the first font build is untested).

## 1.14.1
- Fixed Settings rows being cut off below "UI Mode".

## 1.14.0
- **Minecraft 1.21.11.** The mod now targets 1.21.11 (it no longer loads on 1.21.1). It uses
  Mojang's official mappings, because Fabric stopped updating Yarn after 1.21.11.
- **Floating headphone button removed.** Open the panel with **K** (rebind it in Controls);
  press K or Esc again to close. The "Show Floating Button" and the unused
  "Auto Resolution Scale" settings are gone.
- Mod Menu integration removed (it was not registered anyway).
- Source and search chips are wider so their text is not cut off.
- World lyrics were rewritten for the new 1.21.11 renderer (untested).

## 1.13.2
- **Draggable scrollbars.** Settings and the song list now have a scrollbar on the right edge
  that you can drag (or tap above/below the thumb to page).
- **Settings:** labels are no longer cut off on the left; the card scales with the screen so
  more rows fit on a phone. A drag on a slider row only grabs the slider when you move sideways
  first, otherwise it scrolls.

## 1.13.1
- Text no longer overlaps on small screens: text sizes now follow the panel size (before they
  had a large minimum). The panel uses a little more of the screen.

## 1.13.0
- **New panel layout (Large only).** Song list on the left, a "now playing" card with a big
  cover and the next queued songs on the right, player strip along the bottom. Before, the
  Large size only stretched the empty box and the content stayed in one corner. The whole
  panel is scaled to fit the screen. Compact and the "Panel size" setting are removed.
- **Settings scrolls by touch.** Drag the list with a finger (with momentum); tap to
  change a value; sliders still drag sideways. The card now fits small screens.

## 1.12.5
- **Sound now works on launchers without Java Sound.** Playback goes to the game's own
  OpenAL first, then to Java Sound. If both fail, the panel shows why.
- **YouTube Music playback fixed.** Songs use YouTube's WebM/Opus audio (new pure-Java
  Opus decoder) and start playing while they download instead of after the whole file.
  Saved songs are kept as `.mka` and play too. (YouTube's M4A files are fragmented and
  could not be opened.)
- **Panel size.** The panel now always fits the screen: UI Scale 100% is a comfortable
  fit, and the setting scales that. "Auto Resolution Scale" no longer changes anything
  (it is always on). Compact and Large both follow the rule.
- Shorter, readable playback error messages; the full error is in `logs/latest.log`.
- NOTICE.md rewritten for the Java port; the permission files are in `docs/`.
- `build.yml` fixed and extended (see the workflow).

## 1.12.4
- First Fabric port of LeviTunes 1.12.4 for Minecraft 1.21.1.
