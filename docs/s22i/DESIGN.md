# S22i Home: design

A replacement for the iFit software on a NordicTrack S22i console. It rides without an iFit
account, plays YouTube and Netflix with live metrics on top, uploads rides to Strava, and lets
Zwift and other apps control the bike.

## Goals

| Goal | How |
|---|---|
| Basic rides with live power, cadence, speed, resistance, incline | Direct USB link to the motor board (FitPro protocol), from Hyperborea |
| Change resistance and incline from the screen | Hyperborea dashboard and floating overlay |
| YouTube, Netflix and other apps | Home screen launcher with app tiles. The ride overlay floats over any app |
| Upload workouts to Strava | New `:ecosystem:strava` module: OAuth, FIT upload, offline retry queue |
| Zwift, MyWhoosh, Rouvy etc. | Bike broadcasts as a standard FTMS smart trainer over BLE and Wi-Fi (DirCon) |
| Structured workouts | Hyperborea's program engine (intervals, ERG) |
| Reversible | `restore-ifit.sh` re-enables iFit |

Out of scope for v1: iFit's video classes and Google Maps routes (licensed content), and
automatic incline from Zwift gradients. FTMS sim mode carries gradients, and Hyperborea's
program engine is the place to add that later.

## How other projects talk to the bike

There are three ways in. I read the source of each before choosing.

| Approach | Used by | How it works | Verdict |
|---|---|---|---|
| **Log scraping + fake swipes** | [QZ / qdomyos-zwift](https://github.com/cagnulein/qdomyos-zwift) with [QZ Companion](https://github.com/cagnulein/QZCompanionNordictrackTreadmill) | Tails iFit's log (`/sdcard/.wolflogs/`, or `.valinorlogs/log.latest.txt` on GlassOS) for `Changed Watts/RPM/Resistance/Grade` lines. Sets resistance with `input swipe 1845 y1 1845 y2` over iFit's on-screen slider (`y = 803 − 23.777 × level` on the S22i) | iFit must stay on screen, so you can't watch Netflix. It breaks when iFit changes its UI or log format, and lags 0.5–1 s. **No** |
| **iFit gRPC (GlassOS)** | QZ "gRPC" builds | Talks to `com.ifit.glassos_service` the way the iFit UI does | Needs iFit installed, updated and signed in. Only on newer firmware. iFit can close it any time. **No** |
| **FitPro over USB (direct)** | [Hyperborea](https://github.com/ball2jh/Hyperborea) (MIT), [STRIDE](https://github.com/keranm/strideApp) (Apache-2.0), [treadmill-deck](https://github.com/tmass1/treadmill-deck), QZ FitPro builds | The console tablet talks to the motor board over USB (vendor `0x213C`) using ICON's FitPro v1/v2 protocol. Disable iFit and speak the protocol yourself | Fast, no iFit dependency, works with any app on screen. **Yes** |

**Decision: fork Hyperborea.** Its main target is the S22i. It already implements FitPro
v1 and v2 (handshake, telemetry, resistance and incline writes, the USB re-enumeration
watchdog), FTMS over BLE, DirCon over Wi-Fi, ride recording, FIT export, workout programs,
profiles and an overlay. Rewriting roughly 10k lines of reverse-engineered protocol would add
risk and nothing else. The fork adds what's missing and keeps `upstream` as a git remote so
protocol fixes can be merged in.

## Architecture

```
                        ┌─────────────────────── console (Android, 1920×1080) ───────────────────────┐
                        │                                                                            │
  Motor board  ◄─USB──► │  :hardware:fitpro ──► :core Orchestrator ──► :broadcast:ftms (BLE) ─────────┼──► Zwift / MyWhoosh
  (FitPro, 0x213C)      │   (Hyperborea)          │  RideRecorder       :broadcast:wifi (DirCon) ─────┼──► (tablet, PC, Apple TV)
                        │                         │                                                  │
                        │                         ├──► Overlay (metrics + ± buttons, floats on top) ───┼──► over Netflix / YouTube
                        │                         │                                                  │
                        │                         └──► lastSavedRideId ──► StravaManager (new) ──────┼──► strava.com/api/v3/uploads
                        │                                                   └ :ecosystem:strava (new)│
                        │  HomeLauncherActivity (new, HOME) ── tiles → YouTube/SmartTube, Netflix, … │
                        └────────────────────────────────────────────────────────────────────────────┘
```

### What's new in this fork

| Piece | Where | Notes |
|---|---|---|
| `:ecosystem:strava` | `ecosystem/strava/` | Pure Kotlin/JVM module that depends only on `:core`, with 21 unit tests. `StravaAuth` handles OAuth code exchange, refresh and refresh-token rotation, and treats a revoked token as disconnected. `StravaUploader` does the multipart FIT upload and polls for status, mapping duplicates, rate limits and bad files to outcomes. `StravaSync` is a persistent queue with exponential backoff (1 min up to 1 h). `OAuthCallbackServer` is a loopback-only redirect catcher. `RideUploadFactory` builds the FIT file, title and description |
| `StravaManager` | `app/…/org/s22ihome/app/strava/` | Hilt singleton started by `HyperboreaService`. Queues every ride the recorder saves. Drains the queue right away and every 15 minutes |
| `StravaConnectActivity` | same | OAuth in a WebView (works with no browser installed) or in the system browser with the loopback callback (needed for Google/Apple sign-in) |
| `HomeLauncherActivity` + `AppCatalog` | `app/…/org/s22ihome/app/launcher/` | Home screen: RIDE button, media and training tiles that prefer open-source clients, an All-apps drawer and the Strava panel |
| Console scripts | `tools/s22i/` | `check-console.sh` (read-only capability report), `install.sh`, `restore-ifit.sh` |

### Key decisions

- **Strava credentials belong to you.** Strava gives each API app its own client ID and
  secret, and a personal app is enough for one athlete. Shipping a shared secret in an
  open-source APK would leak it. Enter yours in `local.properties` or on the bike.
- **Redirect to `localhost`.** Strava only checks the callback *domain*. Setting it to
  `localhost` lets the console catch the redirect itself, with no server to host.
- **Upload after saving, never during the ride.** A queue on disk survives reboots and
  offline rides. `external_id = s22ihome-<startMs>.fit` lets Strava drop accidental re-uploads,
  which the code treats as success.
- **FIT, not GPX/TCX.** FIT carries power, cadence and heart rate exactly. It's marked
  `cycling / indoor_cycling` and uploaded with `trainer=1`, so Strava files it as a virtual
  ride without GPS. I checked the output decodes, with valid CRC, in the independent `fitdecode`
  parser.
- **Metrics over media.** Hyperborea's overlay already appears whenever a ride is active and
  its own UI isn't showing. Launching Netflix from the home screen gives you metrics and
  resistance buttons on top without extra code.
- **Same package ID as upstream (`com.nettarion.hyperborea`).** The deploy scripts and iFit
  coexistence code depend on it. Different signing keys stop upstream releases from
  overwriting the fork, and self-update stays off unless you set `server.url`. To run both
  side by side, change `applicationId` and the IDs in `tools/s22i/*.sh`.

## Risks

| Risk | Mitigation |
|---|---|
| iFit firmware update wipes the console or relocks ADB | `deploy.sh` disables `com.ifit.eru`, which pushes the updates. Don't re-enable iFit unless you want it back |
| Netflix/Prime need Widevine DRM and may block uncertified devices | `check-console.sh` reports it. Fallbacks are in `MEDIA_APPS.md` |
| Older Android (7.1) on the S22i can't run current YouTube or Zwift apps | SmartTube and NewPipe run on old Android. Zwift can run on another device and pair over FTMS |
| Some consoles can't advertise BLE as a peripheral | Wi-Fi DirCon works everywhere (Zwift: "Wahoo DirectConnect") |
| Old CA store on Android 5–7 | strava.com uses widely trusted CAs. If TLS fails, install a newer WebView/Conscrypt or update the CA store |
| Warranty and safety | You're running unofficial motor-control software. The incline motor moves the frame, so keep the area clear. See Hyperborea's disclaimer |

## Roadmap

1. Build and run on the bike, then fix whatever the first compile and run show. The Android
   code here hasn't been compiled because this environment has no Android SDK.
2. Show "Uploaded ✓ / View on Strava" on the ride detail screen.
3. Gradient-following mode: map FTMS sim-mode grade to the S22i's −10…+20 % incline.
4. Import Zwift/TrainerRoad `.zwo` and `.erg` workouts into Hyperborea's program engine.
5. Intervals.icu and TrainingPeaks upload, reusing the `StravaSync` queue design.
