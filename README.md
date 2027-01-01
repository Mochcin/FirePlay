<p align="center">
  <img src="branding/icon-1024.png" alt="FirePlay" width="160">
</p>

<h1 align="center">FirePlay</h1>

<p align="center">
  <strong>AirPlay 2 and Windows PC Audio for Fire TV and Android TV.</strong>
</p>

<p align="center">
  <a href="#install">Install</a> ·
  <a href="#what-works">What works</a> ·
  <a href="#how-it-works">How it works</a> ·
  <a href="#build-from-source">Build</a> ·
  <a href="#credits">Credits</a>
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Fire%20OS-6%2B-FF9900?style=flat-square&logo=amazon" alt="Fire OS 6+">
  <img src="https://img.shields.io/badge/iOS-17%20%2F%2018-000000?style=flat-square&logo=apple&logoColor=white" alt="iOS 17/18">
  <img src="https://img.shields.io/badge/AirPlay-2-lightgrey?style=flat-square" alt="AirPlay 2">
  <img src="https://img.shields.io/badge/License-GPL--3.0-blue?style=flat-square" alt="License GPL-3.0">
</p>

---

## Why

AirReceiver, AirScreen, and AirPin all charge money to do AirPlay on Fire TV.
Every open-source attempt I found on GitHub was either abandoned, audio-only,
or required a Raspberry Pi. FirePlay exists because Fire TV already has the
hardware to decode H.264 and play ALAC, and it should be able to do AirPlay
without a license fee or a second computer in the loop.

```
  iPhone                              Fire TV (FirePlay)
  ------                              ------------------
  Music       --  ALAC audio     -->  ALACDecoder  -->  AAudio out
  Photos      --  H.264 video    -->  AMediaCodec  -->  SurfaceView
  Video       --  AAC-ELD sound  -->  AMediaCodec  -->  AAudio out
  AirPlay 2   --  FairPlay pair  -->  UxPlay protocol library
```

## Install

This fork adds Windows system audio, automatic buffer calibration and Fire OS 6 support.
The upstream APK does not contain PC Audio. Build this branch using the setup below.
See [instrukcja po polsku](pc-audio/PL.md) or the [PC Audio guide](pc-audio/README.md).

From Windows PowerShell in the repository root, after preparing the SDK and native library:

```powershell
$env:FIREPLAY_TV = Read-Host "Fire TV IPv4"
.\fireplay.ps1 doctor
.\fireplay.ps1 install
.\fireplay.ps1 stream -Volume 70
```

Open **PC Audio** on the TV and select **Start receiver**. Use only on a trusted LAN.
AirPlay connections take priority and close the PC screen. The PC receiver only runs in the foreground.

## What works

On an iPhone 13 running iOS 18 talking to a Fire TV Cube 3rd gen (AFTGAZL)
on Fire OS 7.7.1, the following works reliably: lossless Apple Music
playback through the TV speakers, full-resolution photos, photo clip videos
with sound, and generic AirPlay video casts that use H.264 plus AAC-ELD.
iOS picks FirePlay out of the AirPlay device list the same way it picks an
Apple TV.

Two things don't work yet. iPhone screen mirroring from Control Center is
a separate protocol path and is slated for v0.2. Netflix, Disney+, HBO,
and anything else wrapped in FairPlay DRM will never cast to FirePlay,
because Apple doesn't license FairPlay to third-party receivers. That's
a platform restriction, not a bug in this project.

## Status

| Piece | State |
|---|---|
| mDNS advertisement via JmDNS | works |
| iOS 17/18 pairing (FairPlay 2-round) | works |
| Music playback, ALAC to AAudio | works |
| Photo + video path, H.264 via MediaCodec to SurfaceView | works |
| Video sound, AAC-ELD via MediaCodec to AAudio | works |
| Per-device identity on multi-receiver LANs | works |
| Auto-launch when iPhone connects, including cold boot | works |
| iPhone screen mirroring | works |

## How it works

The protocol layer under `lib-uxplay/` is a vendored copy of
[FDH2/UxPlay](https://github.com/FDH2/UxPlay) (GPL-3). It handles SRP-6a
pairing, FairPlay emulation, RAOP RTP demux, and NTP sync. Everything
above that is native Android.

Audio runs through `audio_renderer_aaudio.cpp`. ALAC packets from the
Music app go through Apple's open-source
[ALACDecoder](https://github.com/macosforge/alac), produce PCM, and land
on an AAudio output stream. AAC-ELD from video sources takes a detour
through `AMediaCodec` on the way to the same stream.

Video runs through `video_renderer_mediacodec.cpp`. H.264 NAL units from
the iPhone feed straight into `AMediaCodec` configured for hardware
decoding. The decoder writes directly to an `ANativeWindow` backing a
SurfaceView, so frames never touch the CPU after they arrive.

Discovery was the painful part. Android's built-in `NsdManager` advertises
well enough for Android clients but flakes out with Apple's `dnssd` resolver,
especially in the face of background renotification. The fix was dropping
back to [JmDNS](https://github.com/jmdns/jmdns) and building the Bonjour
TXT record by hand so it matches what a real AirPlay 2 receiver broadcasts.

## Build from source

Use JDK 17, Gradle 8.7, Android SDK platform 34, NDK 27.3.13750724 and CMake 3.22.1.
Set JAVA_HOME and ANDROID_HOME. This checkout does not include a Gradle wrapper.
For AFTMM use armeabi-v7a. If the native archive is missing, prepare it first
in a Bash environment with the host NDK, Perl, make, curl and sha256sum:

```bash
bash build-openssl-android.sh
gradle :app:assembleDebug -PfireplayAbi=armeabi-v7a
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

The OpenSSL helper targets 32-bit ARM only. Other ABIs need their matching libcrypto.a.
On Windows use [fireplay.ps1](fireplay.ps1) after preparing OpenSSL. Run
`.\fireplay.ps1 help` for all commands. Preserve your existing debug signing key for updates.

## PC Audio (experimental)

The [Windows sender](pc-audio/rust-sender) captures WASAPI loopback. A separate AudioTrack
plays PCM on the Fire TV. Choose manual buffers or run **Auto benchmark** during continuous
music. It measures queue depth and discontinuities, not total speaker latency.
[Commands and troubleshooting](pc-audio/README.md) · [Polski](pc-audio/PL.md)

## Credits

This project stands on top of other people's work:

- [FDH2/UxPlay](https://github.com/FDH2/UxPlay), the AirPlay 2 protocol
  stack, vendored under `lib-uxplay/` (GPL-3).
- [macosforge/alac](https://github.com/macosforge/alac), Apple's
  open-source ALAC decoder (APSL).
- [KDAB/android_openssl](https://github.com/KDAB/android_openssl), prebuilt
  OpenSSL for Android.
- [libimobiledevice/libplist](https://github.com/libimobiledevice/libplist),
  the Apple property list parser (LGPL-2.1).
- [jmdns/jmdns](https://github.com/jmdns/jmdns), Apple-compatible Bonjour
  in pure Java.

## Legal posture

I'm not a lawyer and this is not legal advice. It's a description of what
this project does and doesn't do, in case someone ever asks.

FirePlay contains no Apple code, no Apple-signed binaries, no Apple SDK,
and no files redistributed from Apple's developer resources. The protocol
implementation under `lib-uxplay/` is vendored from
[FDH2/UxPlay](https://github.com/FDH2/UxPlay), a GPL-3 clean-room reverse
engineering project that has been public on GitHub since 2020. The ALAC
decoder is Apple's own open-source release under the APSL. OpenSSL,
libplist, and JmDNS are their respective upstream licenses. The Kotlin
and native C glue code in this repo is GPL-3 via UxPlay.

The project does not attempt to circumvent any DRM. FairPlay-protected
content from Netflix, Disney+, HBO, and anything else that asks the
receiver to prove a FairPlay license cannot play through FirePlay, and
that is by design. If those services played through a non-Apple
receiver, that would be a DRM bypass. They don't, and this project
doesn't try to make them.

FirePlay is an interoperability tool. It exists to let an Android or
Fire OS device act as a generic AirPlay 2 receiver for content the user
already has the right to watch or listen to. Photos from your own camera
roll, music you own or subscribe to, videos from apps that cast without
DRM. That's the whole scope.

"AirPlay" appears in this README as a descriptive term for the
Apple-defined protocol this receiver speaks. No Apple trademarks or logos
are used in branding. The app is not distributed on the Amazon Appstore,
and any future store distribution (F-Droid, direct APK) will carry the
same posture.

If you're Apple and you have concerns, open an issue. I'd rather have
the conversation than a surprise DMCA.

## Support

If FirePlay saved you the AirReceiver subscription, or if you just think
open-source AirPlay on Android should exist, contributions toward keeping
it maintained are welcome.

<p align="center">
  <a href="https://paypal.me/jimnoneill"><img src="https://img.shields.io/badge/Donate-PayPal-00457C?style=for-the-badge&logo=paypal" alt="Donate via PayPal"></a>
</p>

## License

GPL-3.0, inherited from UxPlay. See [LICENSE](LICENSE).
