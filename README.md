# Apna Siri ("Hey Man")

A hands-free Android voice assistant with no cloud AI. Say **"Hey Man"**, then ask in your own words:

- `open <app>` · `call <contact>` · `play <song / artist / album / playlist>` · `take me to <place>`
- `pause` · `resume` · `next` · `previous` · `volume up/down`
- Incoming call: `answer` · `reject` · `silent`
- `nothing` (or tap anywhere else on the screen) cancels.

Only a small overlay bar is shown while it listens; the app never takes over the screen.
Replies and questions are spoken aloud (on-device text to speech).

## How it works

- `WakeService`: foreground service. Vosk (offline, restricted to the phrase "hey man") waits for the wake word; it only fires if "hey man" is the whole utterance, short, and recognised with enough confidence (stricter while audio is playing). Android's speech recognizer then hears the command.
- `CommandParser`: plain rules, no AI: filler words ("can you please…"), many phrasings, typos in the first word. `Replies` understands yes/no and vehicle answers.
- Directions: `Places` looks the spoken place up with Android's geocoder, the assistant reads the address back and asks yes/no, then asks car / two-wheeler / bicycle / walking, then starts Google Maps.
- Calling: contacts are matched fuzzily; if the match is not exact it asks "Call Mummy?" first.
- Music: `Spotify` (official Web API, PKCE login, Premium) searches and plays; without it, play/pause/next use media keys and "play" only opens the music app's search.
- `Actions`: apps, call answering via `TelecomManager`. `ListeningBar`: the top overlay; a tap anywhere cancels.
- `app/src/main/assets/profile.json`: your app names, places, contacts, music app, custom phrases, `wakeConfidence`.

## Spotify setup (once)

1. Create an app at developer.spotify.com/dashboard with redirect URI `com.apnasiri://spotify-callback`.
2. Paste its client ID into the app (or `spotifyClientId` in `profile.json`) and tap **Connect Spotify**.

## Permissions

None are granted at install; `MainActivity` asks on first Start: microphone, phone, contacts, notifications, display over other apps. `INTERNET` is declared only for the Spotify API.

## Build

1. `scripts/fetch-model.ps1` downloads the ~40 MB Vosk speech model into `app/src/main/assets/model` (not stored in git).
2. `./gradlew assembleDebug` or `./gradlew assembleRelease` (needs JDK 17+ and the Android SDK).

The release build is signed with the local debug key. Updates must be signed with the same key, so back up `~/.android/debug.keystore` or add your own signing config.

## Testing without speaking

The text box in the app runs a typed command through the same pipeline. With the service running, a developer hook simulates a heard command and the spoken answers to its questions:

```
adb root
adb shell "am start-foreground-service -n com.apnasiri/.WakeService -a com.apnasiri.SIMULATE --es text 'take me to india gate' --es replies 'yes|car'"
adb logcat -s ApnaSiri
```
