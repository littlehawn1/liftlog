# Lift Log (standalone app)

A gym workout tracker that runs on its own, without claude.ai. It installs from the browser like a normal app (it gets an app-drawer icon and works offline) and keeps all data on the phone.

## What it does

Version 2 brings in everything from the Power Plant gym app except accounts and coaches. Nothing is sent anywhere: there's no sign-in, and all data stays on the phone.

- **Train**: today's program workout (if you have a program) and your own routines. Each set is a row with last time, weight, reps and a done check; sets can be warm-up (W), drop (D) or to failure (F). Warm-up sets are worked out for barbell lifts, with plate math and your choice of bar. Rest timer with a beep. Supersets and circuits run round by round. Missed program workouts from the last two weeks are listed under today's.
- **Program**: a multi-week program, week by week and day by day, on set weekdays or done in order. Prescriptions like `3x5 @75%`, `3x8 @RPE8`, `4x8-10 @135`, `3x30s`, `4x20yd @180` or `3x15 @ red band`. Percentages use your max (Profile). Load a program file, try the 6-week sample, or have the AI coach write one.
- **Routines**: your own routines, rotated in order, with automatic weight increases (top of the rep range on every set → heavier next time; three sessions under it → about 10% deload).
- **Finishing a workout**: a full-screen NICE WORK! with the exact total lifted and a fun whole-number comparison (with a drawing), a shareable image card, then the workout laid out as planned vs. what you did.
- **Progress**: weekly working sets per muscle, a chart per exercise, personal records, Lose It food import and a bodyweight log. Open any finished workout to see **planned vs. what you did**, and edit it if you made a mistake.
- **Coach (AI, copy/paste)**: the app builds a prompt with your data and question; you paste it into Claude (or any AI chat) and paste or share the answer back. Changes in its ```` ```liftlog ```` block are listed for approval, with undo. The AI coach can now also **write a whole program** (`save_program`) and **set your maxes** (`set_max`).
- **Health Connect (Android app)**: finished workouts can go to Health Connect (automatically, or with Send), so Lose It counts them, with calories estimated from the workout length and your bodyweight.
- **Watch and lock screen**: optional. Your phone's Now Playing controls (Apple Watch, Wear OS, lock screen, headphones, car) show the next set and count down the rest; ⏭ marks the set done, ⏮ undoes it, ⏯ ends the rest. A "Rest is up" notification can tap your wrist. Playing these controls pauses music on the phone.
- **Bands**: band exercises are logged by colour; a set can use several bands or two of the same, or a band typed in. Set your own band colours in Profile.
- **lb or kg**: switch any time. Logged workouts keep the units they were saved in and are converted for display, so switching never changes your history.
- **Exercise guide**: muscles worked, steps, cues and common mistakes, plus a demo video for every exercise in the library (YouTube): the Power Plant gym's video library where it covers the exercise, and form tutorials from YouTube for the rest. Videos need an internet connection. Your own videos go in `videos/<exercise id>.mp4`.
- **Backup / restore** as a JSON file (older Lift Log backups restore too). **Export my workouts** saves your log as a file to send to a coach.

Existing Lift Log data on the phone (`ll3.` storage keys) carries over: workouts, routines, settings and AI coach history.

## Files

| File | Purpose |
| --- | --- |
| `index.html` | App shell |
| `styles.css` | Styles (orange-over-grey palette, light and dark) |
| `app.js` | All app logic |
| `program.js` | Program format: reading prescriptions, weeks and dates, warm-ups, bands |
| `sample.js` | The 6-week sample program |
| `exercises.js` | Exercise guide text |
| `videos.js` | Demo video links by exercise |
| `videos/` | Your own demo videos, one per exercise, named by exercise id |
| `sw.js` | Service worker: offline cache and automatic updates |
| `manifest.webmanifest` | Install info, icons, share target |
| `icons/` | App icons |

No build step. Serve the folder over HTTPS (or `localhost`) and it works.

```sh
cd app && python3 -m http.server 8765   # then open http://localhost:8765
```

## Releasing an update

1. Change the code.
2. Bump `VERSION` in `sw.js` and `APP_VERSION` in `app.js` (keep them the same).
3. Deploy. Open copies show **"A new version of Lift Log is ready — Update"** the next time the app comes to the foreground.

## Hosting (needed before phones can install it)

The app must be served from a public HTTPS address. Any static host works, for example GitHub Pages (requires a public repo, or a paid plan for private), Netlify, Cloudflare Pages or Vercel. Point the host at the `app/` folder.

## Android APK

`android/` is the Android wrapper (a Trusted Web Activity made with Bubblewrap). It opens the hosted app in Chrome without the browser bar, so it has every feature, keeps the same data as the installed web app, and updates whenever the site is deployed. The current build is published at `download/lift-log.apk` (on the site: `https://littlehawn1.github.io/liftlog/download/lift-log.apk`).

- Package `io.github.littlehawn1.liftlog`, signed with the Lift Log key (kept outside this repo; every future build must use the same key).
- To hide the browser bar completely, `android/assetlinks.json` has to be served at `https://littlehawn1.github.io/.well-known/assetlinks.json` (the root of the `littlehawn1.github.io` site, not this project's folder). Until then the app shows a thin address bar at the top.
- **Health Connect (version 2.2+):** the app also contains a small native part (`HealthSaveActivity.kt`) that saves a finished workout to Health Connect when the web app opens `liftlog://health?d=…`: a strength-training session plus estimated calories, so Lose It and other apps see it. Turn it on in Profile → Health Connect inside the Android app; “Send past workouts” there sends your history (150 per tap, oldest first). The link can also carry `{"items":[…]}` for several workouts. Write-only; nothing is read. Re-sending updates a workout (same clientRecordId), never duplicates it.
- Rebuild: with JDK 17 and the Android SDK, bump `versionCode`/`versionName` in `android/app/build.gradle`, then in `android/` run `./gradlew assembleRelease bundleRelease` and sign with the Lift Log key (`zipalign` + `apksigner` for the APK, `jarsigner` for the bundle). Don't run `bubblewrap update`: it regenerates the project and would drop the Health Connect code.
- The Play Store takes the `.aab` file from `bubblewrap build` and needs a Google Play developer account.
