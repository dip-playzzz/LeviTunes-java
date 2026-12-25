# LeviTunes for Fabric (Minecraft Java Edition 1.21.1)

A Fabric client mod port of **LeviTunes v1.12.4** (Minecraft Bedrock Android)
to Minecraft Java Edition **1.21.1** on Java 21.

It brings the full LeviTunes feature set to Java Edition:

- **Local music library** — scans `levitunes/music` plus the game's `Music`,
  `Download` and `Downloads` folders, reads tags, duration and embedded /
  sidecar / folder cover art with `jaudiotagger`, and supports MP3, OGG Vorbis,
  FLAC, WAV and M4A/AAC playback.
- **Music panel** (`K` or the floating headphone button) — the v1.12.4 panel
  layout: header with animated logo bars, status chip, Settings and Close
  buttons, search / source / sort row, scrolling song list with drag,
  momentum fling and scrollbar, player strip with shuffle, previous,
  play/pause, next, loop, seek bar, volume bar and mute.
- **Floating headphone button** — draggable HUD button shown when no screen is
  open (`MouseMixin` routes its clicks), hidden while a screen is open.
- **Online source (YouTube Music)** — search songs / albums / playlists, paste
  a playlist link, browse albums and playlists, stream through `NewPipeExtractor`,
  save (download) songs to the local library with cover and `.lrc` sidecars,
  auto radio and a download queue.
- **Playlists and favourites** — `levitunes/playlists.tsv`, create / rename /
  delete lists, add from the row `...` menu, play lists as a queue; Spotify and
  Apple Music import links.
- **Synced lyrics** — LRCLIB lookup with `.lrc` sidecar fallback, shown in the
  panel, as normal on-screen lyrics, as 3D drum-style on-screen lyrics, and as
  **in-world 3D lyrics** (5x7 voxel glyphs rendered in the world; visible in
  third person / F5).
- **Settings screen** — all 16 v1.12.4 options (Volume, UI Opacity, UI Scale,
  Auto Resolution Scale, UI Mode, Library Limit, Show Floating Button, Show
  Lyrics On Screen, Lyrics Style, World Lyrics Color, World Custom Color,
  UI Style Classic/Glass/Blur, Panel size Compact/Large, Stop Playback,
  Import Songs, World Lyrics Glow), also reachable from Mod Menu when installed.
- **Songs import** — Settings > Import Songs opens a native file dialog and
  copies the selected audio files into `levitunes/music`.

## Requirements

- Minecraft **1.21.1** (Fabric)
- Fabric Loader **0.16+**
- Fabric API (required)
- Java **21**
- Mod Menu (optional — the panel has a built-in Settings button either way)

## Installation

1. Build the mod (see below) or use `build/libs/levitunes-fabric-1.21.1-1.12.4.jar`.
2. Put the jar in `.minecraft/mods` together with Fabric API.
3. Launch Minecraft. Press **K** or click the floating headphone button to open
   the panel. Music can be added through **Settings > Import Songs**, by placing
   audio files in `levitunes/music` (or the game's `Music` folder), or from the
   Online source.

## Controls

| Action | Input |
| --- | --- |
| Open panel | `K`, or click the floating headphone button |
| Close panel | `Esc`, or the `X` button |
| Settings | Gear button in the panel header, or Mod Menu > Configure |
| Move panel | Drag the header |
| Song list | Scroll wheel, or drag with momentum |
| Search | Click the search field and type; `Enter` searches, `Esc` leaves the field |
| Row menu | `...` button on a song row |
| Lyrics | `LYRICS` button on the player strip |
| Seek / volume | Drag on the seek or volume bar |
| On-screen lyrics | Drag them to reposition; toggle with Settings > Show Lyrics On Screen |
| In-world lyrics | Settings > Lyrics Style = World (cycle to third person with F5) |

## Files

Everything lives under `<game directory>/levitunes`:

```
levitunes/
  config/config.json     settings and panel state
  music/                 imported songs
  downloads/             saved online songs (+ .info, .jpg, .lrc sidecars)
  playlists.tsv          playlists and favourites
  cache/streams/         cached online streams
  thumbs/                cached online thumbnails
```

## Building

```bash
# Requires JDK 21 and Gradle 8.10.2
export JAVA_HOME=/path/to/jdk21
gradle build
```

The output jar is written to `build/libs/`. The first build downloads
Minecraft, Yarn mappings and the bundled libraries, and takes a while. Gradle
build caching is enabled for subsequent local builds. A GitHub Actions workflow
at `.github/workflows/build.yml` builds the project on pushes, pull requests,
and manual dispatch, then uploads the resulting JAR as a workflow artifact.

## Notes and limitations

- Audio is played through Java Sound at 48 kHz stereo 16-bit with pure-Java
  decoders (JLayer for MP3, LWJGL STB Vorbis for OGG, jflac for FLAC, jcodec
  for M4A/AAC, built-in WAV reader). Online streams are extracted with
  NewPipeExtractor and cached before decoding. YouTube streams that are only
  offered as WebM/Opus cannot be decoded by this stack and fail gracefully.
- Online functionality requires internet access and is subject to YouTube's
  terms; LeviTunes hosts no media and is not affiliated with YouTube, Google,
  Spotify, Apple, Mojang or Microsoft.
- The mod is client-side only; it has not been tested against every server's
  anti-cheat or mod policy. It only plays local audio and draws its own HUD.
- Built and verified to compile against Minecraft 1.21.1 / Yarn `1.21.1+build.3`.
  Runtime audio output and world rendering require a graphical client and were
  not exercised in this headless build environment.

## Credits and license

LeviTunes is by **dip-playzzz**, licensed under **GNU GPL v3.0** (see
`LICENSE`). It is a Fabric/Java port of the LeviTunes v1.12.4 Bedrock mod.
Credits are kept from the original project (`NOTICE.md`):

- **TheRealBatu** — OfflineMusicPlayer V1.6.0 engine/UI base
- **Aurelis / Lyra** — LeviMusic
- **keilasenpai** — World lyrics (via LeviMusic), adapted from **World Analysis**
  by **Ekowat**, derived from **BedrockTools** by **RadiantByte**
- **dip-playzzz** — LeviTunes / LeviMusic

Bundled libraries (shipped via Fabric jar-in-jar) keep their own licenses:
jaudiotagger, JLayer, jflac, jcodec, NewPipeExtractor (GPLv3), nanojson, jsoup,
protobuf-javalite, Mozilla Rhino, jsr305.
