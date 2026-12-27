# Notice and credits

LeviTunes for Fabric is a project by dip-playzzz, Copyright (C) 2026. It is the Java
Edition port of the LeviTunes Bedrock mod and is licensed under the GNU General Public
License v3.0 (see LICENSE).

## Origins
- **LeviTunes / LeviMusic** (dip-playzzz, GPLv3): the direct base of this port. The
  panel layout, settings, playlist and online logic follow the Bedrock mod
  (`NativeMusicUi.cpp`, `YtBridge.java`). LeviMusic itself stays a separate project.
- **OfflineMusicPlayer V1.6.0** by TheRealBatu: LeviMusic's engine and UI are derived from
  it. The author granted written permission (28 November 2026) to use, modify and
  redistribute his code in LeviMusic and LeviTunes and to release LeviTunes under the
  GPLv3, see [docs/PERMISSION-OfflineMusicPlayer.txt](docs/PERMISSION-OfflineMusicPlayer.txt).
  The permission does not change the license of the original OfflineMusicPlayer project.
- **LeviMusic (Aurelis / Lyra)** by keilasenpai, GPL-3.0: the World lyrics idea and the
  5x7 glyph shapes (`WorldFont`, `WorldLyricsRenderer`) come from it. That project is in
  turn adapted from **World Analysis** (Copyright 2026 Ekowat), derived from
  **BedrockTools** by **RadiantByte**. The Bedrock-specific game bindings are not used
  here; the Java renderer is new. keilasenpai was not asked in advance; the GPL-3.0
  licence of that project allows this use, and the original notices are kept.
- **LiquidGlass** by STRV: the liquid-glass look is inspired by his LeviLauncher mod. STRV
  allowed LeviTunes to use his work (verbal permission, relayed by dip-playzzz), see
  [docs/PERMISSION-LiquidGlass.txt](docs/PERMISSION-LiquidGlass.txt). No code of his is
  copied; if any is added later, keep his name in that file.

## Libraries bundled in the jar (Fabric jar-in-jar)
Each keeps its own licence; the list below is to the best of the author's knowledge, check
each project for the exact text.
- **NewPipeExtractor** (TeamNewPipe, GPLv3) and **nanojson**: YouTube search and streams.
- **Concentus** (`io.github.jaredmdobson:concentus`, a Java port of the Opus codec): Opus
  decoding. Opus itself is BSD-licensed; check the Concentus licence text before a
  public release.
- **jaudiotagger**, **JLayer** and **jflac** (LGPL): tags, MP3 and FLAC.
- **jcodec** (BSD): MP4/AAC.
- **jsoup** (MIT), **protobuf-javalite** (BSD), **Mozilla Rhino** (MPL 2.0), **jsr305**.
- **LRCLIB** (https://lrclib.net): open synced-lyrics service, used over its public API.
  Lyrics remain the property of their rights holders.

## Platform
- **Fabric Loader, Fabric API, Loom** (FabricMC) and **Mod Menu** (TerraformersMC, optional).
- **Minecraft** is a trademark of Mojang AB. This is an unofficial mod.

## Ideas studied (no code copied)
- Metrolist and SimpMusic. If any code is copied later, add the project, licence and files
  here.

## Disclaimer
Accessing YouTube Music or any streaming service through a third-party client may
violate that service's terms. Users are responsible for complying with those terms and
local copyright law. LeviTunes does not host any media. LeviTunes is not affiliated with
or endorsed by Spotify, YouTube, Google, Mojang or Microsoft.
