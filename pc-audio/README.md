# FirePlay PC Audio (experimental)

Low-latency Windows loopback sender and Fire TV receiver, independent of the
AirPlay transport. Intended for trusted local networks and the Fire OS 6
(AFTMM, API 25) build. Existing iPhone/AirPlay code, codecs, and buffers remain
unchanged. Select **PC Audio (Low Latency)** on FirePlay's idle screen. An
incoming AirPlay connection stops the PC receiver/test and opens the ordinary
AirPlay screen; disconnect the iPhone before starting PC Audio again.

## First test

1. Build and sideload FirePlay using your existing Android SDK/NDK/OpenSSL setup.
   Keep the same signing key as your installed FirePlay APK.
2. Pair Fire TV with Echo Studio and Echo Sub in Alexa Home Theater. Verify that
   Fire TV itself currently routes regular media sound to both devices.
3. Start FirePlay -> PC Audio (Low Latency). Choose 20 ms, then Start receiver.
4. On Windows run `pc-audio\windows\Start-Test-Tone.cmd`, enter the Fire TV IPv4.
   You should hear a short beep each second. Ctrl+C stops the process.
5. Run `pc-audio\windows\Start-PC-Audio.cmd`, enter the same IP, and play a video
   or music on the default Windows output device. Close and reopen the sender
   if you change the default output or its mix format.
6. If it works, stop the receiver, select 10 ms, start it again, and restart
   the sender. If stutters or underruns increase, return to 20 or 40 ms.

### Rust sender (WASAPI, recommended if Cargo is installed)

```powershell
cd pc-audio\rust-sender
cargo build --release
.\target\release\fireplay-pc-sender.exe FIRE_TV_IP 5055 --tone
# actual Windows system audio:
.\target\release\fireplay-pc-sender.exe FIRE_TV_IP 5055
```

The Rust implementation uses wasapi 0.24.0, requests 48 kHz stereo PCM16 from
the shared-mode audio engine, and sends the same PL01 protocol. It relies on
the Windows MSVC Rust toolchain/linker and Cargo dependencies. If the driver
rejects the requested loopback format, try Windows stereo 48 kHz output or
use the fallback below. This Rust build has not yet been compiled in the
preparation environment.

### C# fallback (no additional SDK or crate downloads)

The alternative Windows sender is C#/.NET Framework with direct WASAPI COM calls; the build
script uses the C# compiler already shipped with Windows 10/11, not NuGet,
Visual Studio, or Rust. It captures the Windows default multimedia endpoint
in shared loopback mode. Mono is duplicated to stereo. Use stereo 48 kHz or
44.1 kHz PCM in `mmsys.cpl` if the device has another mix format. The PC may
continue playing locally: this is loopback capture, not a virtual sound card.
Avoid muting/disabling the endpoint until you know whether your driver still
provides the desired loopback signal.

Manual Windows build and start:

```powershell
cd pc-audio\windows
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\Build-Sender.ps1
.\PentaAudioSender.exe FIRE_TV_IP 5055
# or run a test tone (no WASAPI capture)
.\PentaAudioSender.exe FIRE_TV_IP 5055 --tone
```

## Transport and latency

- UDP port 5055, IPv4 sender. One sender/session is accepted until it goes idle
  (~1.6 s). Restarting the receiver clears the lock.
- 16-bit little-endian stereo PCM, 44.1 or 48 kHz, about 5 ms/packet.
- 20-byte header (all integer fields little-endian):
  magic PL01 [0..3], session u32 [4..7], sequence u32 [8..11],
  sample rate u32 [12..15], frames u16 [16..17], channels u8 [18] = 2,
  flags u8 [19] = 0. Payload is interleaved stereo PCM16.
- 960-byte payload at 48 kHz, 880-byte payload at 44.1 kHz. No fragmentation
  needed on a normal MTU-1500 LAN. Payload bandwidth at 48 kHz is 1.536 Mb/s.
- Jitter buffer reorders packets, discards duplicates and late packets, inserts
  silence for a missed packet, bounds the queue and skips stale backlog rather
  than increasing latency indefinitely. Long idle doesn't advance sequence
  numbers. Windows sends nonblocking UDP, without stale-packet retransmission.
- AudioTrack uses normal media routing, PCM stereo, API 25-compatible calls,
  and a requested buffer size of 10/15/20/40 ms. Network startup and AudioTrack are set independently, so 10 ms does **not** mean 10 ms end-to-end.
  The system can impose a larger effective buffer.

RX/late/missing/reordered/skipped and AudioTrack underruns help identify
network vs application-level problems. Pending frames are an estimate based
on the device's AudioTrack playhead, not an acoustic latency measurement. The
Alexa Home Theater link and hardware buffering are outside this app's control.
No precise sender/receiver clock synchronization yet: long-running clock drift
can still cause concealed or dropped packets. No discovery, encryption,
authentication, background audio, or virtual output device in this version.
Only enter PC mode on your trusted LAN. Do not expose UDP 5055 to the Internet.

## Local delay test

Select Local delay test (receiver stopped) to generate a short beep locally
in AudioTrack together with an approximate visual flash. Film the TV and
record its sound at the same time (e.g. 60 fps). Count frames between flash
and audio onset. This is a rough comparison only: TV panel lag, UI scheduling,
phone recording and sound travel affect the result. If the Echo setup gives
large lag even here, changing the PC network protocol won't eliminate it.
Prefer Ethernet for PC and good 5 GHz Wi-Fi for Fire TV.

## Troubleshooting

- No RX count: correct Fire TV IP, receiver started, same LAN (no guest/AP
  isolation), allow the sender's outbound traffic in Windows Firewall.
- RX count but no sound: try Local delay test and regular Fire TV media. Check
  Home Theater output and TV volume. Try 44.1/48 kHz stereo via Windows sound
  settings. The receiver uses Android's normal media route rather than Bluetooth.
- Music starts only after PC audio plays: some loopback devices stop producing
  frames while idle; this is normal and the receiver reconnects automatically.
- If the IP changes, re-run the Windows script with the new IP.
- Save logs on Windows with an open PowerShell:
  `C:\platform-tools\adb.exe -s FIRE_TV_IP:5555 logcat -d > fireplay-pc-log.txt`

## Auto benchmark

Start normal PC capture and play continuous music. With the receiver stopped, choose
Auto benchmark. It tries the nine combinations of 10/15/20 ms plus 40/40 ms.
Each trial warms up for 2 seconds and measures for 8. Profiles with dropped or
missing frames or reported underruns are excluded. The lowest mean estimated
queue is verified for 20 seconds, with up to two alternative candidates.
A verified pair is saved locally. Stop cancels and restores the previous pair.
A brief gap during each profile change is expected. A silent or disconnected
sender that stops sending datagrams may invalidate the run.

## Windows commands

Run `.\fireplay.ps1 help` in the project root. Set FIREPLAY_TV or pass
`-TV` with an IPv4 address. Use `sender` to test and compile Rust, `tone` to test
the network, `stream -Volume 70` for system audio (0–100 percent, default 100),
and `fallback` for C#. Ctrl+C stops transmission. Run `test` for the Java suites.
The Rust executable also accepts `--volume 70` directly. Only the transmitted PCM is scaled.
