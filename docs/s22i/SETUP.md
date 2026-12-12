# S22i Home: build and install

You need: a computer with Android Studio (or the Android SDK plus JDK 17+), `adb`, and the
bike reachable over ADB. You said you already have developer access.

## 1. Check the console (read-only)

```bash
adb connect <bike-ip>:5555
```

```bash
tools/s22i/check-console.sh
```

Note the Android version, whether Widevine is present and whether the FitPro board is seen.
These decide which media and training apps will work (see `MEDIA_APPS.md`).

## 2. Strava API app (5 minutes, optional)

1. Go to <https://www.strava.com/settings/api> and create an app. Any name works. For website, use anything.
2. Set **Authorization Callback Domain** to `localhost`.
3. Either put the ID and secret in `local.properties`:

   ```properties
   strava.client.id=12345
   strava.client.secret=…
   ```

   or type them on the bike later (Home → Strava).

## 3. Build

```bash
cp local.properties.example local.properties   # then set sdk.dir (and Strava keys)
```

```bash
./gradlew :ecosystem:strava:test :ecosystem:workouts:test :core:test
```

```bash
./gradlew :app:assembleStandardRelease
```

The release APK is signed with your debug key unless you add `release.jks` (see
`local.properties.example`). Keep using the same key, because Android refuses updates signed
with a different one.

## 4. Install

```bash
cp app/build/outputs/apk/standard/release/*.apk release/Hyperborea/apps/
```

Also drop any extra APKs into `release/Hyperborea/apps/`, such as SmartTube, Firefox or
Aurora Store. Then:

```bash
tools/s22i/install.sh
```

This records the iFit packages so they can be restored. It then runs Hyperborea's deploy,
which installs the APKs, disables iFit and reboots. Finally it sets **S22i Home** as the home
screen and grants the overlay permission.

On first launch, accept the USB permission prompt and tick "Always". Then open **Strava** on
the home screen and connect.

## 5. Riding

- **Ride:** tap RIDE, then start pedalling. Change resistance and incline with the dashboard
  buttons or the physical buttons on the handlebars.
- **Ride while watching:** start a ride, press Home, open Netflix or YouTube. The metrics bar
  floats on top with ± buttons. Drag it wherever you like.
- **Structured workouts:** set your FTP in your profile first (the Ride app's profile screen),
  then Home → Workouts → Start. The bike holds each target wattage (ERG), with a 3-2-1 beep
  before each change. A floating panel shows target, time left and what's next, with
  −5 % / +5 % / Skip / Stop. It also works over Netflix. Stop pedalling and the workout
  pauses. To add your own `.zwo` (Zwift, whatsonzwift.com) or `.erg` / `.mrc` (TrainerRoad,
  Golden Cheetah) files:

  ```bash
  adb push "My Workout.zwo" /sdcard/Android/data/com.nettarion.hyperborea/files/workouts/
  ```

  Don't run a workout while Zwift is controlling the bike, because both would set the
  resistance.
- **Zwift or MyWhoosh on another device:** pair with "Hyperborea" in the app's Bluetooth
  power/controllable trainer list, or use Wahoo DirectConnect on the same Wi-Fi network.
- **Finishing:** stop the ride. It's saved, then uploaded to Strava as an indoor ride titled
  e.g. "Evening Indoor Ride", with avg/NP power, cadence and TSS in the description. Rides
  recorded offline upload when Wi-Fi comes back.

## Undo

```bash
tools/s22i/restore-ifit.sh
```

Add `--uninstall` to remove S22i Home completely. iFit is re-enabled, gets its home screen
back, and may update itself on first boot.

## Staying current with upstream

```bash
git fetch upstream
```

```bash
git merge upstream/main
```

Most of the fork's changes are in new files (`ecosystem/strava`, `org/s22ihome/**`,
`tools/s22i`, `docs/s22i`). The few edits to upstream files are marked `s22i-home`, so
conflicts should be rare.
