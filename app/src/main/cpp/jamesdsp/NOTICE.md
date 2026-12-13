# JamesDSP in Plonker

This directory vendors the DSP engine from **JamesDSP / libjamesdsp**, the
cross-platform audio effect library behind RootlessJamesDSP, together with
RootlessJamesDSP's impulse-response toolbox. The tree, the JNI bridge and the
Kotlin side are adapted from Auris
(https://github.com/OreoMuncher45/Auris, GNU GPL v3), which ported them from
RootlessJamesDSP; this notice started as BitChord's.

- Rootless JamesDSP: https://github.com/ThePBone/RootlessJamesDSP (the wrapper
  app is GPL-3.0)
- libjamesdsp upstream: https://github.com/ThePBone/JamesDSPManager
  (`extensions` branch, commit `1b9f89dbd4b332a07724beb41d58bc2ffcb05395`)
- Engine license: GNU General Public License **v2.0**. The upstream license
  text is in `LICENSE` in this directory.
- Compatibility note, kept from BitChord's notice: Plonker is GPLv3, and
  GPLv2-only code cannot simply be combined into a GPLv3 work. Settle the
  engine's licensing before treating the integration as cleared for a public
  release.

## What is vendored

- `libjamesdsp/`: the engine source tree, byte-identical to the submodule
  RootlessJamesDSP builds (`app/src/main/cpp/libjamesdsp/Main/libjamesdsp/jni/jamesdsp/jdsp`),
  with the adjacent `cpthread.c` / `cpthread.h`.
- `EELStdOutExtension.c` / `.h`: Liveprog's stdout hook.
- `toolbox/`: RootlessJamesDSP's libjdspimptoolbox (impulse response loading
  and offline resampling, with its own copy of libsamplerate), built as
  `libbitchord_jdsp_toolbox.so`.
- `jni/JamesDspJni.cpp`: the JNI bridge, a port of RootlessJamesDSP's
  `JamesDspWrapper.cpp`, built as `libbitchord_jamesdsp.so`.

It does not include Rootless JamesDSP's AudioRecord capture or AudioEffect
session wrapper: the engine runs in-process on the Float32 stream Plonker
already decodes, scoped to its own two ExoPlayer instances for crossfade. The
Kotlin side is `dsp/`, `playback/audio/JamesDspProcessor.kt`,
`playback/audio/JamesDspNative.kt` and the JamesDSP settings pages
(`ui/screens/JamesDspScreen.kt`, `ui/screens/JamesDspPages.kt`).

The bundled `Convolver/`, `DDC/` and `Liveprog/` assets come from the reference
app unchanged, except that the 7.7 MB `Convolver/Church.wav` impulse response is
left out to keep the APK small. Any `.wav` or `.irs` file can be imported from
the Convolver page instead.

## Updating

Re-copy the `jdsp` directory from the libjamesdsp commit above. The bridge only
uses the public `jdsp_header.h` API. Keep the `-Wno-incompatible-*` flags in
`CMakeLists.txt` unless a newer engine revision has fixed the old C
function-pointer declarations for Clang 18.
