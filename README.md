<p align="center"><img src="docs/screenshots/emblemds-banner.png" alt="EmblemDS" width="800"></p>

<p align="center"><b>Fire Emblem Awakening, Shadows of Valentia and Fates, rebuilt to run natively on dual-screen Android handhelds.</b></p>

<p align="center">
  <a href="https://github.com/teton-dev/EmblemDS/releases">Download</a> ·
  <a href="#the-games">The games</a> ·
  <a href="#recall-fate">Recall Fate</a> ·
  <a href="#hd-textures">HD textures</a> ·
  <a href="#hd-cutscenes-experimental">HD cutscenes</a> ·
  <a href="#install">Install</a> ·
  <a href="#where-its-going">Roadmap</a>
</p>

<p align="center"><a href="docs/screenshots/emblemds-battles-60fps.mp4"><img src="docs/screenshots/emblemds-battles.jpg" alt="Battles in Awakening, Shadows of Valentia and Fates side by side, at 4× resolution with HD textures, on the AYN Thor" width="900"></a><br>
<sub>Awakening, Shadows of Valentia and Fates on the AYN Thor: 4× resolution, HD textures, 60 fps combat. Click for the 60 fps video.</sub></p>

EmblemDS takes your own copies of the 3DS Fire Emblem games and turns their code into native ARM64 on your handheld.
There is no 3DS processor being emulated while you play, so each game has room to run at up to 4× resolution and a
steady 60 fps in cutscenes and attack animations, on both screens, the way a handheld with two displays should.

It is built for two devices, and tuned for them: the **AYN Thor** and the **Retroid Pocket Duo**.

> **Status:** early, but playable. All three games have been tested on the AYN Thor (Snapdragon 8 Gen 2) and the
> Retroid Pocket Duo with their US releases. Awakening has had the most play; Fates and Shadows of Valentia have been
> played through their early chapters, so expect bugs later on.

EmblemDS was called ExaltDS while it played Awakening alone. It updates in place over ExaltDS and keeps your saves.

EmblemDS contains **no game files**. You need your own legally obtained, decrypted copy of each game you play.

## Why EmblemDS

- **Made for two screens.** The top and bottom screens use the device's own two displays, with the top screen in
  true 16:9. No letterboxing, no stretching a single window across both.
- **Native, not emulated.** Each game's code is recompiled once, on your device, from your own copy. Graphics still translated.
- **Sharper than the original.** Up to 4× resolution, HD texture packs you import yourself, and a no-glow option so
  bright scenes stay clean instead of washing out.
- **Smooth.** Cutscenes and in-game attack animations run at 60 fps, at the original speed or faster.
- **Recall Fate** for Awakening. Take back any move, not just the last one. More below.
- **One app, three games.** Set each game up once, then pick it from the game picker. No PC step, no extra tools.

## The games

<p align="center"><img src="docs/screenshots/emblemds-picker.gif" alt="Choosing a game in the game picker and starting it" width="720"></p>

The game picker shows every game you've set up, with its cartridge and art taken from your own copy. Choose one and
press A to play. With one game set up it starts straight away, and a checkbox starts the last game you played. In game,
**Switch or add game** in the sidebar goes back to the picker (save first: unsaved progress is lost).

| | Awakening | Shadows of Valentia | Fates |
| --- | :---: | :---: | :---: |
| Up to 4× resolution, 16:9 | ✓ | ✓ | ✓ |
| 60 fps combat | ✓ | ✓ | ✓ |
| HD texture packs | ✓ | ✓ | ✓ |
| HD cutscenes from your own video | ✓ | ✓ | ✓ |
| DLC | ✓ | ✓ | ✓ |
| Mods | ✓ | ✓ | ✓ |
| Recall Fate, feet mod, Bonus Box | ✓ | | |

Fates runs as the **Special Edition** cartridge, which holds all three paths. Birthright, Conquest and Revelation as
separate releases come later.

## Recall Fate

<p align="center"><img src="docs/screenshots/exaltds-recall-fate.jpg" alt="Recall Fate listing the actions of a turn" width="720"></p>

Fire Emblem is a game of consequences, and sometimes you want to see how it would have gone. In Awakening, Recall Fate
adds a new entry to the battle map menu, similar to Mila's Turnwheel or the Time Crystal, that lists every turn and
every action of the current battle, each named after what happened: Pick one and the battle returns to just before it.

- Go back to before any earlier action or turn, not only the last one.
- Rewind the last five turns of a battle.
- It sits in the game's own battle menu, in the game's own style.

<p align="center"><img src="docs/screenshots/exaltds-recall-fate-intro.jpg" alt="Robin and Chrom's introduction to Recall Fate" width="720"></p>

A short scene between Robin and Chrom introduces it the first time you reach the world map.

Recall Fate (Naga's Tear) is on by default. You can turn it off during setup, or later in the sidebar (this needs a restart).
It's still experimental, so keep regular saves as you normally would.

## HD textures

<p align="center"><img src="docs/screenshots/hd-awakening.jpg" alt="Awakening: a conversation with the original textures and with an HD texture pack" width="900"></p>
<p align="center"><img src="docs/screenshots/hd-echoes.jpg" alt="Shadows of Valentia: a conversation with the original textures and with an HD texture pack" width="900"></p>
<p align="center"><img src="docs/screenshots/hd-fates.jpg" alt="Fates: a conversation with the original textures and with an HD texture pack" width="900"></p>
<p align="center"><sub>The same moment with the original textures and with an HD texture pack, at 4× resolution on the AYN Thor; below each, one face enlarged.</sub></p>

Every game takes an HD texture pack made for Citra or Azahar. In the sidebar, open **Mods / textures** and choose
**Import texture pack…**, then pick the pack's folder, ZIP or 7z. On the Retroid Pocket Duo, a pack with 6,700 pictures had no measurable cost in
battle frame rate.

## HD cutscenes (experimental)

The games' anime cutscenes are 400×240 video on the 3DS. If you have your own HD copy of them, such as a rip of the
*Fire Emblem: HD Movie Collection* Blu-ray (from Japan's *Valentia Complete* set) or another recording, EmblemDS can
play your HD version in their place, in all three games. The 3D cutscenes stay as they are.

- **Nothing is included.** EmblemDS ships no cutscenes, video files or pictures from the games. It only uses the video
  you choose and your own game file.
- **Import once per game.** In the sidebar, open **Mods / textures**, choose **HD movies from your video** and pick the
  video. EmblemDS decodes the game's own movies from your copy and searches your video for each of them. It finds where
  each one starts, any black bars, how the picture is framed, the frame rate and the brightness, then matches it to the
  game frame by frame. It then renders the matched frames into HD clips on your device, with the device's own video
  encoder, and checks each clip. For Awakening this takes about 8 minutes on the AYN Thor for a 15-minute video. Then
  use **Apply and restart**.
- **While you play,** EmblemDS recognises each frame of a movie as the game plays it and draws your HD frame of the same
  moment over it. The game's own sound and subtitles stay. Anything your video doesn't have, such as a missing movie or
  a fade added by whoever recorded it, plays as the original.
- **What video works:** one file holding a game's movies, in any order. It can have intros or other footage between
  them, and some movies can be missing. MP4, MKV, TS or AVI with H.264, HEVC, MPEG-2 or VP9 video, progressive or
  interlaced.
- **Experimental.** All three games have been imported from the Blu-ray on the Retroid Pocket Duo, and Awakening from a
  1080p recording on the AYN Thor. The HD clips take about 0.6 GB per game; **Remove HD movies** deletes them.

## Clean, bright 3D

The game's glow effect adds a haze around bright areas, and at higher resolutions it gets heavier. The **No glow**
option removes it, so characters and grass stay crisp without a halo and without the scene going dull.

<p align="center"><img src="docs/screenshots/exaltds-no-glow.jpg" alt="The same scene with the original glow and with No glow" width="900"></p>

## Everything else

- **Widescreen 16:9** and resolution up to 4×, in every game.
- **microSD card:** set a game up on the card, or move it there later. The game file, DLC, HD textures, HD movies and
  mods go to the card; the game's code and saves stay on internal storage.
- **Feet on the ground** (Awakening): the feet mod from the
  [Fire Emblem: Awakening recompilation project](https://github.com/Zelkin1/fe-awakening-recomp), built from your copy.
- **Bonus Box** (Awakening): the SpotPass bonus teams and items, unlocked in the game.
- **Mod packs** as a folder, ZIP or 7z (experimental).
- **A sidebar** (press Back in game) with save states, Quick Save and Quick Load, a performance monitor, a clock, mods,
  and GPU drivers.
- **Updates from inside the app.**

<sub>The screenshots here use HD texture packs that are not included: the [AAHD texture pack](https://gamebanana.com/mods/400809) for Awakening, mikeyX's texture pack for Shadows of Valentia, and the Combined HD Pack for Fates.</sub>

## Where it's going

EmblemDS targets the Thor and the Retroid Pocket Duo first, and it will stay that way until the games and performance
are fully polished on them. Support for single-screen devices and phones is planned after that, not before. It isn't
supported today, and it's better to do it properly later than to do it partly now. Fates' separate Birthright,
Conquest and Revelation releases are next on the game side.

## Requirements

| | |
| --- | --- |
| **Device** | AYN Thor or Retroid Pocket Duo. 64-bit ARM, Android 11 or newer, Vulkan 1.3. |
| **Games** | US releases, each as a decrypted `.3ds`/`.cci` or `.cia`: Fire Emblem Awakening (`00040000000A0500`), Fire Emblem Echoes: Shadows of Valentia (`00040000001B4000`), Fire Emblem Fates Special Edition (`0004000000179800`). |
| **DLC** | Optional: each game's decrypted DLC `.cia`. |
| **Storage** | Per game: its size plus about 1 GB free during setup; its size plus about 0.3 GB after. |
| **Memory** | 6 GB of RAM minimum; 8 GB or more recommended. Setup runs a compiler on every core. Tested with 16 GB. |

## Install

1. Download the latest APK from the [Releases page](https://github.com/teton-dev/EmblemDS/releases).
2. Install it. Later versions update from the sidebar (**Check for updates**); install over the app, **don't uninstall
   first** or you lose your saves. ExaltDS updates to EmblemDS the same way.
3. Open EmblemDS, choose a game file and, if you have it, its DLC file. Choose internal storage or the microSD card.
   Then press **Set up**.
4. Setup copies the game into the app, builds the mods from it and recompiles the game's code for your device. On the
   AYN Thor this takes about 5 to 8 minutes per game; keep EmblemDS open and the device charging. Your saves are kept,
   and you can delete your own copy of the game file afterwards.
5. Press **Play**. To add another game, choose **Switch or add game** in the sidebar. Settings, mods, texture packs and
   save states are in the sidebar too: press Back in game.

## Privacy

EmblemDS asks once whether to share **anonymous diagnostics**: device model, chipset and GPU names, Android version, RAM,
frame-rate totals and crash locations (library and offset), tied to a random ID. Never your name, accounts, IP address,
files, saves or game data. Change it any time in the sidebar. Update checks ask GitHub for the latest release and send
nothing else.

## Reporting a bug

Attach a log to every crash or freeze report, and say which game it was. In the sidebar, choose **Save diagnostic log**:
it saves the log to `Download/exaltds_logs` on your device. After a crash, EmblemDS offers to save the log from that run
the next time you open it. If the game freezes, save the log from the sidebar before you close it. Nothing is uploaded.
The log contains app file paths and file names, so read it before you share it.

## Building

EmblemDS is built from this repository (a fork of [Zakuroishi](https://github.com/Sekyleky/Zakuroishi), whose own
README is [docs/zakuroishi.md](docs/zakuroishi.md)) on Windows with `android/scripts/build-windows.ps1 -Flavor exalt`,
the Android SDK and NDK r30, a JDK and Rust 1.95. The on-device compiler comes from `android/exalt/clang-kit.py`.
HD cutscene import needs FFmpeg for Android: build it with `android/scripts/build-ffmpeg.sh` and pass its folder to
`build-windows.ps1` as `-FFmpeg <folder>`.

## Credits and licenses

EmblemDS is built on [Zakuroishi](https://github.com/Sekyleky/Zakuroishi) and [Zakuro](https://github.com/fearkov/zakuro)
(MIT), with game code recompiled by [3dsrecomp](https://github.com/fearkov/3dsrecomp) (MIT). The feet mod is from the
[Fire Emblem: Awakening recompilation project](https://github.com/Zelkin1/fe-awakening-recomp) (MIT). The on-device
compiler is [LLVM/Clang](https://llvm.org) (Apache-2.0 with LLVM exceptions), as built for Android by
[Termux](https://github.com/termux/termux-packages). HD cutscene import decodes video with [FFmpeg](https://ffmpeg.org)
(LGPL-2.1-or-later, shipped as its own unmodified libraries). The banner's lettering is Noto (SIL Open Font License).
All notices, including the libraries the compiler needs, are in
[`android/exalt/THIRD_PARTY_NOTICES.md`](android/exalt/THIRD_PARTY_NOTICES.md) and in the app.

Not affiliated with Nintendo or Intelligent Systems. Fire Emblem is a trademark of Nintendo.
