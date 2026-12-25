# Third-party notices

Alpaca is built on other people's work. This file lists that work, its license, and what
the license requires.

The licenses were read from each project's own repository. Upstream terms can change, so
check them again before you redistribute.

## Alpaca itself: GPL-3.0-or-later

Alpaca's own code is under the GNU GPL, version 3 or later (see `LICENSE` and the license
section of the README). There are two additional permissions under section 7. Effect
plug-ins, visualizer presets and skins may use any license, because they reach the app
only through its documented formats. And Alpaca may be combined and distributed with the
Google Play Billing Library, which is not free software (see its section below).

The source SDK is Apache-2.0 (`LICENSE-APACHE-2.0`). It consists of `core/model`,
`core/playback`, `core/network`, `core/packapi` and `pack/common`, the modules a music
source compiles against. A source is its author's own app and may carry any license. The
player uses these modules like any other Apache-2.0 library.

Everything below keeps its own terms. With one exception, none of them conflicts with the
GPL: Apache-2.0 and LGPL-2.1 code can be combined with GPLv3 code, and BSD, MIT, OFL and
the Bitstream Vera license only ask for attribution. The exception is the Google Play Billing Library, which is why
it has an additional permission of its own. One thing to watch: GPLv2-only code cannot be combined with the Apache-2.0
libraries this app links.

## projectM: LGPL-2.1

<https://github.com/projectM-visualizer/projectm>

The Milkdrop-compatible visualizer engine. Alpaca calls its C API to render `.milk`
presets. See `docs/projectm-integration.md`.

What LGPL-2.1 requires here:

- **Dynamic linking.** `libprojectM-4.so` ships as a separate library in the APK and is
  never linked statically into Alpaca's code. This keeps the user's right to replace it.
- **The license text.** The build copies projectM's `LICENSE.txt` into the APK as the
  asset `licenses/projectM-LGPL-2.1.txt` (`:app:bundledLicenses`).
- **A record of modifications.** projectM is built unmodified. If a patch is ever
  needed, it gets recorded in `visualizer/projectm/third_party/PATCHES.md`, beside the
  submodule, with a description and a date.
- **Relinking.** The projectM revision is pinned, the NDK and CMake flags are listed
  below, and the JNI glue is in this repository, so a user can rebuild against their own
  projectM.

The current build:

| | |
|---|---|
| Source | `third_party/projectm` at the repository root, git submodule pinned to tag `v4.1.8` |
| Build | `visualizer/projectm/src/main/cpp/CMakeLists.txt` (`add_subdirectory`; shared libs, playlist on, SDL UI/tests/docs off, vendored GLM and projectM-eval) |
| Toolchain | NDK 28.2.13676358, CMake 3.22.1, `ANDROID_STL=c++_shared` |
| Shipped | `libprojectM-4.so` and `libprojectM-4-playlist.so`, separate shared objects, per ABI |
| Local patches | none |

The LGPL applies to projectM, not to Alpaca's own source, as long as projectM stays
dynamically linked.

## AVS (vis_avs): BSD 3-clause

<https://github.com/grandchild/vis_avs>

Winamp's Advanced Visualization Studio. Nullsoft released the source in 2005 under a BSD
3-clause license (Copyright 2005 Nullsoft, Inc.), and the grandchild/vis_avs repository
maintains it. `:visualizer:avs` is a new implementation in Kotlin. Where exact arithmetic
matters (blend modes, blur kernels, the Effect List's frame flow, the beat detector, the
spectrum's log curve, component field semantics) the code is transcribed from that source
and marked "Transcribed from vis_avs". No C++ is vendored or linked. This notice is the
attribution the license asks for. The name Nullsoft is not used to promote this app.

That repository also carries, under the same license, effects that were separate plug-ins
for the original: the Convolution Filter by Tom Holden, Texer II and Picture II by Steven
Wittens, AVSTrans by TomyLobo, and rewrites of Normalise and Triangle (TomyLobo), Color Map
and Texer (Steven Wittens), Add Borders and Framerate Limiter (Goebish), and Global
Variables and MultiFilter (Semi Essessi). `:visualizer:avs` implements them from that source
the same way. The dot Texer II draws when a preset names no picture is the plug-in's own
21 by 21 image from that repository.

## AVS-File-Decoder: MIT

<https://github.com/grandchild/AVS-File-Decoder>

`AvsParser` and `BodyFields` in `:visualizer:avs` read the `.avs` preset format. The
framing and each component's field layout are transcribed from this decoder's tables, with
attribution in the code. No code is vendored.

## projectM-eval: MIT

<https://github.com/projectM-visualizer/projectm-eval>

The ns-eel expression evaluator that AVS presets are scripted in.
`visualizer/avs/third_party/projectm-eval` is a git submodule, built by
`visualizer/avs/src/main/cpp/CMakeLists.txt` and linked statically into
`libalpaca_avs.so`. projectM's build uses its own vendored copy.

## AnAmp music importer

The music importer, its JNI bridge, and Soulseek workflow are adapted from the
MIT-licensed anAMP 3.8 Android project. The vendored soulseek-rs-lib and other
Rust dependency notices are included in `app/src/main/assets/LICENSE-imports.txt`.
The native source and license are in `import-native/`.

## MilkDrop

MilkDrop and MilkDrop 2 are by Ryan Geiss and originally shipped with Winamp. projectM
renders their `.milk` presets. No MilkDrop source code is included.

## Webamp: MIT

<https://github.com/captbaritone/webamp>

By Jordan Eldredge. Its reverse-engineered sprite maps (`js/skinSprites.ts` and the window
CSS) are the reference for every sprite rectangle in `SpriteMap.kt` and for the skin
engine's Winamp quirks. The coordinates are facts about the Winamp skin format,
transcribed with attribution.

The modern skin engine, walkit, takes two more things from Webamp. Its table of script calls
the engine answers is generated from Webamp's transcription of `std.mi`, Nullsoft's header
for the skin script library: class ids, method names and parameter counts. Its script parser
reads compiled skin scripts by the layout that Webamp's `maki-bytecode.md` describes. Both
say so in walkit's code.

## Wasabi SDK: zlib

Nullsoft's Wasabi SDK (499g), under the zlib license, is a reference for how the modern skin
engine, walkit, behaves. Comments that name one of its files point at the behavior
read there. No SDK source is included.

## Liberation Sans: SIL OFL 1.1

<https://github.com/liberationfonts/liberation-fonts>

Bundled as `app/src/main/assets/fonts/LiberationSans-Regular.ttf`. It is
metric-compatible with the Arial that `PLEDIT.TXT` names and renders the playlist text.
The license text is in `docs/LiberationSans-LICENSE.txt`, and the build copies it into the
APK as the asset `licenses/LiberationSans-OFL-1.1.txt`.

## DejaVu Sans Condensed: Bitstream Vera license

<https://github.com/dejavu-fonts/dejavu-fonts>

Bundled unmodified, regular and bold, in the default element set modern skins build on
(`app/src/main/resources/nl/mattix/alpaca/wal/defaultset/fonts/`). It stands
in for the Windows fonts that Winamp modern skins name without carrying them, with widths
close to Tahoma's. The fonts are Bitstream Vera with DejaVu's changes, which are in the
public domain, and glyphs from Arev, under Arev's license, whose terms match Bitstream
Vera's. The license text is in
`DejaVu-LICENSE.txt` beside the fonts, and the build copies it into the APK as the asset
`licenses/DejaVu-Bitstream-Vera.txt`.

## Google Play Billing Library: Android SDK License

<https://developer.android.com/google/play/billing>

The tip jar on Preferences > Support Alpaca buys its tips through Google Play, and Google
Play accepts purchases only through this library. It comes from Google's Maven repository
as `com.android.billingclient:billing-ktx`, brings the Google Play services libraries it
depends on, and ships inside the build Google Play hands out. Only `PlayTill.kt` in `:app`
uses it. The APK on the releases page is built without it (`-Palpaca.store=none`).

It is under the Android Software Development Kit License
(<https://developer.android.com/studio/terms>), which is not an open-source license and
cannot be combined with GPL code on the GPL's own terms. So Alpaca's license carries an
additional permission under section 7 of the GPL, worded in the license section of the
README: Alpaca may be combined with this library and distributed that way, and the GPL
keeps applying to all of Alpaca's own code.

A build without the tip jar has no need of the permission: remove the dependency and
`PlayTill.kt`, and give `TipJar` a `Till` that never connects.

## Libraries the app links against

These come from Maven and ship inside the APK. All are permissive and ask only for
attribution, which this file and the in-app licenses screen give.

| | | |
|---|---|---|
| AndroidX and Jetpack Compose (incl. Media3, Navigation, Lifecycle) | Apache-2.0 | <https://github.com/androidx/androidx> |
| Kotlin and kotlinx.coroutines | Apache-2.0 | <https://github.com/JetBrains/kotlin> |
| Material Components for Android | Apache-2.0 | <https://github.com/material-components/material-components-android> |
| Coil 3 | Apache-2.0 | <https://github.com/coil-kt/coil> |
| NewPipe Extractor v0.27.2 | GPL-3.0-or-later | <https://github.com/TeamNewPipe/NewPipeExtractor/tree/v0.27.2> |
| nanojson | Apache-2.0 | <https://github.com/TeamNewPipe/nanojson> |
| jsoup | MIT | <https://jsoup.org/license> |
| Rhino | MPL-2.0 | <https://github.com/mozilla/rhino> |
| Protocol Buffers | BSD-3-Clause | <https://github.com/protocolbuffers/protobuf> |
| OkHttp | Apache-2.0 | <https://github.com/square/okhttp> |
| LuaJ | MIT | <https://github.com/luaj/luaj> |

## walkit: GPL-3.0-or-later

<https://github.com/mattijsf/walkit>

The modern skin engine, in Rust: it runs every modern skin the app opens. It is the same author's work under the same
license as Alpaca, and arrives as the Android library `nl.mattix.walkit:walkit`.

## The licenses screen

`app/.../ui/prefs/Notices.kt` holds the same list for the in-app licenses screen, because
LGPL-2.1, the OFL and the Bitstream Vera license require something the installed app has to
carry. `NoticesTest`
reads every `implementation(...)` in every module and fails when one has no entry. It also
checks that the projectM revision on that screen is the tag in the table above.

## The intro: DJ Mike Llama's music, terms unverified

"Llama Whippin' Intro" by DJ Mike Llama is the track every Winamp install shipped with.
Its license has not been established. The original file is not in this repository.

The app plays `app/src/main/assets/audio/andamp-intro.mp3`, which is a derivative of that
recording. The instrumental, the drum fill and the animal sounds are the original audio,
unchanged. The two spoken phrases were replaced with a new recording made for this
project. Because the music is the original, the file carries whatever terms the original
carries.

## The bundled skins

walkit classic and walkit modern are walkit's example skins, `examples/skins/` in the
walkit repository (<https://github.com/mattijsf/walkit>). A script there draws every picture
pixel by pixel, so they carry walkit's license, GPL-3.0-or-later.

Alpaca Dark, Alpaca Light and Alpaca Spot, which the Mac app ships, are generated by `skin/`,
a Python build in this repository that writes all three from one source and checks that the
output is reproducible byte for byte. The art is licensed under Creative Commons Attribution
4.0: use it, change it and share it, with credit to Mattix. The Python that draws it is GPL
like the rest of the code. No Nullsoft skin art is in this repository.

## Preset packs: not bundled

`.milk` presets (for example
[Cream of the Crop](https://github.com/projectM-visualizer/presets-cream-of-the-crop)) and
`.avs` presets, including Winamp's own, carry their authors' terms and are not in this
repository. The app loads them at runtime from storage the user chooses. The one pack the
app ships, the "Alpaca" AVS pack, is this project's own: its presets are written in code
(`visualizer/avs/.../author/AlpacaPack.kt`).
