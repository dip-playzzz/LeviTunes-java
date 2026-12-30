# LeviTunes for Fabric (Minecraft Java Edition 1.21.11)

A Fabric client mod port of **LeviTunes v1.12.4** (Minecraft Bedrock Android)
to Minecraft Java Edition **1.21.11** on Java 21.

It brings the full LeviTunes feature set to Java Edition:

- **Local music library** — scans `levitunes/music` plus the game's `Music`,
  `Download` and `Downloads` folders, reads tags, duration and embedded /
  sidecar / folder cover art with `jaudiotagger`, and supports MP3, OGG Vorbis,
  FLAC, WAV and M4A/AAC playback.
- **Music panel** (press `K`) — header with animated logo bars, status chip, Settings and Close
  buttons, search / source / sort row, scrolling song list with drag,
  momentum fling and scrollbar, player strip with shuffle, previous,
  play/pause, next, loop, seek bar, volume bar and mute.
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
- **Settings screen** — Volume, UI Opacity, UI Scale,
  UI Mode, Library Limit, Show Lyrics On Screen, Lyrics Style, World Lyrics Color, World Custom Color,
  UI Style Classic/Glass/Blur, Stop Playback,
  Import Songs, World Lyrics Glow).
- **Songs import** — Settings > Import Songs opens a native file dialog and
  copies the selected audio files into `levitunes/music`.

## Requirements

- Minecraft **1.21.11** (Fabric, Loader 0.18.1 or newer, Fabric API)
- Fabric Loader **0.16+**
- Fabric API (required)
- Java **21**

## Installation

1. Build the mod (see below) or use `build/libs/levitunes-fabric-1.21.11-1.14.3.jar`.
2. Put the jar in `.minecraft/mods` together with Fabric API.
3. Launch Minecraft. Press **K** to open
   the panel. Music can be added through **Settings > Import Songs**, by placing
   audio files in `levitunes/music` (or the game's `Music` folder), or from the
   Online source.

## Controls

| Action | Input |
| --- | --- |
| Open panel | `K` (rebind it in Controls) |
| Close panel | `K` or `Esc`, or the `X` button |
| Settings | Gear button in the panel header |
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
export JAVA_HOME=/path/to/jdk21
./gradlew build          # or: gradle build
```

The output jar is written to `build/libs/`. The first build downloads
Minecraft, Yarn mappings and the bundled libraries, and takes a while.

## Notes and limitations

- Audio goes to the game's own **OpenAL** (works wherever the game has sound, including
  phone launchers), with **Java Sound** as the fallback, at 48 kHz stereo 16-bit.
  Decoders are pure Java: JLayer for MP3, LWJGL STB Vorbis for OGG, jflac for FLAC,
  jcodec for M4A/AAC, Concentus for Opus, and a built-in WAV reader. Online songs use
  YouTube's WebM/Opus audio and **play while they download**; M4A is only a fallback
  (YouTube's M4A files are fragmented and may not open).
- Online functionality requires internet access and is subject to YouTube's
  terms; LeviTunes hosts no media and is not affiliated with YouTube, Google,
  Spotify, Apple, Mojang or Microsoft.
- The mod is client-side only; it has not been tested against every server's
  anti-cheat or mod policy. It only plays local audio and draws its own HUD.
- This mod is built by GitHub Actions. It is tested by hand on a phone launcher; if
  something does not work, report the message shown in the panel and the lines with
  "LeviTunes" in `logs/latest.log`.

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
jaudiotagger, JLayer, jflac, jcodec, Concentus, NewPipeExtractor (GPLv3), nanojson,
jsoup, protobuf-javalite, Mozilla Rhino, jsr305. See `NOTICE.md`.

## Custom font
Copy `.ttf` or `.otf` files into the phone folder `Download/LeviTunes` (songs go there too, then press Import Songs), open Settings and press **Font** to switch between them. Pick a font that has the letters of your language.
