# Changelog

Versions follow the Bedrock mod: a hotfix adds 1 to the last number.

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
