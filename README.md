# JARVIS for Wear OS

A watch-first Wear OS assistant scaffold with an Android phone companion. The watch owns the interface and voice interaction; the phone relays text to Firebase AI Logic and the Gemini Developer API. Gemini generation runs in Google's cloud. This project does not include a local language model or wake-word listener.

## What works in this scaffold

- Native Wear OS app using Kotlin and Compose for Wear OS.
- Large press-to-talk control, runtime microphone permission, visible listening state, speech transcript, text entry, and Android text-to-speech replies.
- Short-lived, in-memory recent activity with a clear control. No chat history or raw audio is persisted by JARVIS.
- Wear OS Data Layer request/reply path between matching watch and phone app IDs.
- Android companion gateway calling Firebase AI Logic from the phone.
- Firebase App Check debug provider in debug builds and Play Integrity provider in release builds.
- Explicit phone-side mock mode for emulator UI/transport work. It defaults off, is marked as mock on the watch, and makes no cloud request.
- Real Gemini cloud calls default off and require an explicit phone-side confirmation after checking the Firebase plan and model's current free-tier eligibility.
- A persistent phone-side pause after recognized quota errors; cloud calls remain paused until the user explicitly chooses Resume.

Speech recognition uses Android's `SpeechRecognizer`. Android documents that recognition may stream audio to a remote recognition service. JARVIS does not save that raw audio, but this is not an offline speech feature. Only press-to-talk is implemented; leaving the app stops active recognition. The spoken or typed transcript travels through the Wear OS Data Layer to the phone and then to Firebase AI Logic when Gemini mode is enabled.

## Capability matrix

| Capability | Status | Notes |
|---|---|---|
| Watch-native assistant screen | **Implemented** | Wear OS Compose UI with dark surfaces, cyan/amber accents, large controls, and status states. |
| Press-to-talk and speech transcription | **Implemented** | User initiated; microphone permission is requested on first use. Requires a speech recognition service and may require internet. |
| Text input and spoken Gemini replies | **Implemented** | Text-to-speech uses Android TTS on the watch. |
| Multi-turn conversation context | **Not implemented** | Each question is an independent request; prompts/replies are not retained as model history. |
| General questions and everyday assistance | **Requires setup** | Configure Firebase AI Logic, App Check, and an eligible Gemini Developer API project. |
| Recent activity | **Implemented** | Only the current app session in memory; cleared by the user or when the app process ends. |
| Development mock replies | **Implemented** | Explicitly enabled in the phone companion; visibly labeled and never used as a silent Gemini fallback. |
| Gemini current-information search/grounding | **Not implemented** | No search tool or grounding request is enabled. |
| Timers, alarms, and reminders | **Not implemented** | The watch's Remind shortcut explains that nothing has been scheduled. Scheduler, permission, and confirmation flow are still needed. |
| Calendar lookup or event creation | **Requires integration** | Calendar provider, account consent, permissions, validation, and confirmation are not implemented. |
| Calls or messages | **Not implemented** | No phone action is available; future sending/placing requires explicit user confirmation. |
| Notifications and phone controls | **Not implemented** | No notification listener or control API is connected. |
| Smart-home control | **Requires service setup** | No smart-home service or authorization is connected. |
| Persistent personal memory | **Not implemented** | No personal data is saved. There is no memory store to review or delete. |
| “Hey JARVIS” wake word | **Not supported in this stage** | No background microphone service. Wear OS policy, hardware support, and battery impact require separate research and real-device validation. |
| Oraimo OSW-8000N support | **Proof of concept (headset mode)** | The watch's Bluetooth-calling mic and speaker carry voice to and from the phone app. Nothing is installed on the watch. See [Oraimo Watch 6N](#oraimo-watch-6n-osw-8000n). |

Gemini output is displayed/spoken as text only. There are no callable assistant actions in this version, so a model response cannot trigger calls, messages, reminders, or device controls.

## Windows and Wear OS emulator setup

1. Install the latest stable **Android Studio** for Windows. In SDK Manager, install Android SDK Platform 36 and Platform-Tools. Android Studio's bundled JDK is sufficient; no separate paid tool is needed.
2. Open this repository's root folder in Android Studio and allow Gradle sync. Select the JDK bundled with Android Studio if prompted.
3. In **Tools > Device Manager**, create a **Wear OS Small Round** virtual device using a recent Wear OS system image. For phone-gateway testing, create an Android phone emulator with Google Play services too.
4. Build/run the `wear` configuration on the watch emulator and the `phone` configuration on the phone emulator. Pair the emulators in Device Manager's Wear OS pairing flow. The apps share the same application ID/signing config so the Wear OS Data Layer can identify the pair.
5. To verify the watch-to-phone path without creating Firebase resources, open **JARVIS Companion** on the phone emulator, select **Enable explicit mock replies**, then ask from the watch. The reply is deliberately labeled `MOCK REPLY — NOT GEMINI`.

To build both APKs from PowerShell in the repository root, run `.\gradlew.bat :wear:assembleDebug :phone:assembleDebug`. This downloads the standard Gradle distribution on first use; it does not run automated tests.

The repo has no Firebase config or credentials. Firebase setup is optional for building and testing the mock transport path.

## Oraimo Watch 6N (OSW-8000N)

The Watch 6N runs a proprietary RTOS (MOYOUNG platform, firmware `8000N-8KE2-1.1.0`), not Wear OS, so `wear-debug.apk` cannot run on it. There is no SDK or app loader, so Compadre runs on the phone and uses the watch as its screen, button, mic and speaker.

### What was checked

| Path | Finding |
|---|---|
| SDK, third-party apps, app loader, firmware replacement | None. The firmware is closed and has no way to install apps. Compadre never flashes or writes firmware. |
| BLE service `0xFEEA` | MOYOUNG's documented-by-the-community protocol (the same one Gadgetbridge uses). Checked against an HCI capture of oraimo Health talking to this watch. Compadre uses only two parts of it: **show a message** (`0x41`, "other app" type) and **hear the Find phone button** (`0x62`). |
| oraimo Health notification mirroring | Only apps on its built-in list are mirrored, so Compadre notifications don't reach the watch. The watch link above replaces this. |
| Bluetooth calling | Standard Hands-Free device: the watch mic and speaker can be used through public Android audio APIs. |
| Animated "talking" faces, lip-sync | Not possible: faces are static images with fixed widgets. |

### What works

- **Watch link** (phone, background): connects to the watch next to oraimo Health, shows every Compadre reply on the watch screen as a "Compadre" message (with vibration), and opens Compadre when you press **Find phone** on the watch.
- **Headset mode**: Compadre listens through the watch mic and speaks the reply through the watch speaker over the Hands-Free link.
- **Memory**: say "remember …" to save a note, "forget that" to delete the last note. Every answered question is saved too. When you ask something, the most related memories are sent to Gemini as context, so "where did Maya want to eat?" can be answered from an earlier note.
- **Wake word**: say "hey compadre", "hola compadre" or "oye compadre" near the phone. The phone listens offline with [Vosk](https://alphacephei.com/vosk/) (small Spanish model, Apache 2.0) and a grammar that only knows those phrases. On a match the watch buzzes and the voice screen opens hands-free, listens through the watch, answers, closes, and listening resumes. The watch itself can't listen continuously: its mic is only reachable through a Bluetooth call, which would drain the watch and block calls.
- **One breath**: "hey compadre, who is …?" works without pausing. After the wake word, the question is heard by the phone mic (no wait for the watch audio link); the answer goes to the watch screen and is spoken through the watch.
- **Web search**: Gemini can use Google Search (grounding) for current facts. On by default, with a **Web search** on/off button. If the model or key doesn't allow the search tool, Compadre asks again without it. Search has its own free-tier daily limit.
- **Phone app**: a **What you can say** list of every command, and a box to type to Compadre (answers also go to the watch).
- **Phone-side commands** (no cloud): remember, what do you remember, forget that, what time is it, what's the date, stop listening, help. The full list is in [`CompadreCommands.kt`](phone/src/main/kotlin/com/kareso/jarvis/gateway/CompadreCommands.kt).
- **Gemini** with your own free API key (see below), off until you turn it on.

### Try it (command line)

0. The wake word model isn't in Git. Download `vosk-model-small-es-0.42.zip` from https://alphacephei.com/vosk/models, unzip it to `phone/src/main/assets/model-es/`, and create a file `uuid` in that folder containing `vosk-model-small-es-0.42`.
1. Build: `$env:JAVA_HOME="C:\Program Files\Android\Android Studio\jbr"; .\gradlew.bat :phone:assembleDebug`
2. Install over USB: `adb install -r phone\build\outputs\apk\debug\phone-debug.apk`
3. Keep the watch paired in oraimo Health, and connected for **calls** in Android Bluetooth settings.
4. In Compadre: **Start watch link** (allow Nearby devices and Notifications), then **Send test message to watch**. The watch should show "Compadre: Hello from Compadre".
5. Tap **Let the watch's Find phone button open Compadre** and allow *Display over other apps*. Press **Find phone** on the watch: Compadre opens and listens.
6. Tap **Listen for "hey compadre"** and allow the microphone. A "Compadre is listening for its name" notification stays up while it's on, with a **Stop listening** button.
7. Test without the cloud: **Enable explicit mock replies**, then say "remember the gate code is 4417" and ask "what's the gate code?". The mock reply lists which memories would be sent.
8. For real answers, add your Gemini API key and turn Gemini on (next section).

### Limits

- The watch shows Compadre's replies as messages; it has no Compadre screen of its own, no typing, and no live status.
- The wake word is heard by the phone's mic, so the phone must be within earshot. Always-on listening uses extra phone battery, and there can be occasional false triggers or misses.
- Messages are cut to 32 characters for the title and about 512 bytes for the text.
- While the voice screen has the audio link open, the watch shows its call screen.
- Pressing Find phone also makes oraimo Health ring the phone, if that feature is on in oraimo Health.

## Gemini setup (API key)

1. Open [Google AI Studio](https://aistudio.google.com/), sign in, and choose **Get API key** > **Create API key**. A project without billing uses the free tier, which has rate limits.
2. In Compadre on the phone: **Add Gemini API key**, paste it, and save. The key is encrypted with an Android Keystore key and stored only in the app's private storage on that phone. It's sent only to `generativelanguage.googleapis.com` in a request header.
3. Tap **Enable Gemini after free-tier check** and confirm.

Provider and model are set in [`AiConfiguration.kt`](phone/src/main/kotlin/com/kareso/jarvis/gateway/AiConfiguration.kt): provider `gemini-api-key`, model `gemini-4-hydrogen` (unchanged). The previous Firebase AI Logic provider is still in the code and can be selected there again; it needs `phone/google-services.json` and App Check setup.

Never put the key in source, Gradle files or Git. If billing is later enabled on the key's Google Cloud project, requests may be charged; Compadre can't see or change billing. On a recognized quota error, Compadre pauses cloud requests until you choose Resume. The free tier may use submitted content to improve Google's products.

## Data and privacy

- The mic starts only after the user taps **TAP TO TALK** and grants Android's runtime microphone permission. The interface shows `LISTENING • MIC ACTIVE`; tapping **STOP** ends capture.
- Android's speech recognition implementation may send audio to its own recognition service. The app does not record, retain, or log audio.
- When Gemini mode is enabled, the recognized transcript or typed prompt goes to the phone (over the Wear OS Data Layer, or directly from the Oraimo voice screen) and then to the Gemini API, together with related memories. The response is displayed, spoken, and shown on the Oraimo watch.
- Memories (your notes and past questions with answers) are stored only in the app's private database on the phone, capped at 5,000 entries, and excluded from backups. **Delete all memories** on the phone removes them permanently.
- The watch's recent list is in-memory only and includes only responses from the current app process. It is not uploaded or persisted.
- The Data Layer is restricted by Google Play services to matching app IDs and signatures and encrypts watch/phone traffic. Do not put credentials in Data Layer messages.
- Mock mode sends no prompt to Google. It is an explicit transport/UI demo, not an AI model. Real Gemini requests also require a separate confirmation in the phone app and stay disabled until then.
- The app does not log prompts, responses, audio, the Gemini API key, Firebase configuration secrets, or App Check tokens.

## Official references checked

- [Firebase AI Logic Android getting started](https://firebase.google.com/docs/ai-logic/get-started?api=dev)
- [Firebase AI Logic supported models](https://firebase.google.com/docs/ai-logic/models)
- [Firebase AI Logic App Check](https://firebase.google.com/docs/ai-logic/app-check)
- [Firebase AI Logic pricing](https://firebase.google.com/docs/ai-logic/pricing)
- [Firebase AI Logic quotas](https://firebase.google.com/docs/ai-logic/quotas)
- [Gemini Developer API pricing and free-tier terms](https://ai.google.dev/gemini-api/docs/pricing)
- [Wear OS app creation and emulator setup](https://developer.android.com/training/wearables/get-started/creating)
- [Wear OS Data Layer API](https://developer.android.com/training/wearables/data/overview)
- [Android SpeechRecognizer reference](https://developer.android.com/reference/android/speech/SpeechRecognizer)

## Current limitations

This is the first staged scaffold, not full Alexa parity. Gemini setup has not been performed for you; no Firebase project, account, terms, billing, or external service was changed. Free-tier access is model/project/account dependent and cannot be verified until you configure your own Firebase project. Voice recognition and TTS depend on the emulator/watch's installed Android services. No automated tests were added or run.
