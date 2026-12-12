# YouTube, Netflix and other apps on the S22i

The console is a 1920×1080 Android tablet without Google certification, and S22i units ship
anywhere from Android 7.1 to 9+. Run `tools/s22i/check-console.sh` first. What works depends on
its answers.

## Getting apps onto the bike

| Source | Use for | Notes |
|---|---|---|
| **APK in `release/Hyperborea/apps/`** | Anything you have an APK for | `install.sh` installs everything in that folder |
| **[Aurora Store](https://auroraoss.com/)** (open source) | Play Store apps without Google services | Anonymous login works for free apps |
| **[F-Droid](https://f-droid.org/)** | NewPipe, Firefox (Fennec), Jellyfin, VLC | Open source only |
| **GitHub releases** | SmartTube | Download from the project's own releases page only |

Only install APKs from the official project or store. Re-hosted APKs are a common way malware
spreads.

## Per app

| App | Android 7.x console | Android 9+ console | Notes |
|---|---|---|---|
| **YouTube** | SmartTube or NewPipe | Official app, SmartTube or NewPipe | SmartTube's TV-style UI suits a 22" screen and blocks ads. The launcher prefers it if installed |
| **Netflix** | Hard | Needs Widevine | Without Widevine the app won't play. With L3 Widevine (typical on uncertified devices) you get SD only. If the app refuses the device, Netflix in Firefox is the fallback (also SD) |
| **Prime Video / Disney+** | Same as Netflix | Same as Netflix | DRM-bound like Netflix |
| **Plex / Jellyfin / VLC** | ✓ | ✓ | No DRM, so your own media plays at full quality. The most reliable option for films |
| **Spotify** | ✓ (older APK) | ✓ | |
| **Zwift** | ✗ (needs Android 9+) | Possible, may be slow | Usually better on a tablet, PC or Apple TV, paired with the bike over FTMS |
| **MyWhoosh / Rouvy / Kinomap** | Check each app's minimum | ✓ | Pair with the bike's FTMS signal |
| **Browser** | Firefox | Firefox or Chrome | Useful for Strava sign-in with Google/Apple |

## Metrics over the video

Start a ride first, then open the app from the home screen. The overlay needs the "display over
other apps" permission. `install.sh` grants it, or run:

```bash
adb shell appops set com.nettarion.hyperborea SYSTEM_ALERT_WINDOW allow
```

## Sound

The S22i has built-in speakers. Bluetooth headphones pair through Android Settings, which you
can reach from Home → All apps → Android settings.
