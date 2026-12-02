# Apna Siri ("Hey Man")

A hands-free Android voice assistant with no cloud AI. Say **"Hey Man"**, then:

- `open <app>` · `call <contact>` · `play <song / artist / album>` · `directions to <place>`
- Incoming call: `answer` · `reject` · `silent`

Only a small overlay bar is shown while it listens; the app never takes over the screen.

## How it works

- `WakeService`: foreground service. Vosk (offline, restricted to the phrase "hey man") waits for the wake word, then Android's speech recognizer hears the command.
- `CommandParser`: plain regex rules, no AI. Add phrasings there.
- `Actions`: launches apps, music, Maps, calls; answers/declines calls through `TelecomManager`.
- `ListeningBar`: the top overlay indicator.
- `app/src/main/assets/profile.json`: your app names, places, contacts, music app and custom phrases.

No permission is granted at install; `MainActivity` asks for each on first Start (microphone, phone, contacts, notifications, display over other apps). The app declares no INTERNET permission.

## Build

1. `scripts/fetch-model.ps1` downloads the ~40 MB Vosk speech model into `app/src/main/assets/model` (not stored in git).
2. `./gradlew assembleDebug` or `./gradlew assembleRelease` (needs JDK 17+ and the Android SDK).

The release build is signed with the local debug key. Updates must be signed with the same key, so back up `~/.android/debug.keystore` or add your own signing config.

## Testing without speaking

The text box in the app runs a typed command. With the service running, a developer hook simulates a heard command:

```
adb root
adb shell "am start-foreground-service -n com.apnasiri/.WakeService -a com.apnasiri.SIMULATE --es text 'open camera'"
adb logcat -s ApnaSiri
```
