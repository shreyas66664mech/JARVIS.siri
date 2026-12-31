# JARVIS.siri (version 1.13)

Android voice assistant by Shreyas. The app is named **Assistant** on the home screen.

**[⬇ Download JARVIS.apk (version 1.13, 130 MB)](https://github.com/shreyas66664mech/JARVIS.siri/releases/latest/download/JARVIS.apk)** and follow [the install steps](#how-to-install-jarvis-on-your-phone).

There is also a [JARVIS for Windows](https://github.com/shreyas66664mech/Jarvis.windows) (version 1.13). The two work together.

## What it can do
**Every day**
- Works over any app: say "Hey Jarvis". The ball jumps through a circle of light and a small black pill opens round the camera, so the screen stays free. Its three lines are red for the owner and blue in guest mode. Tap the pill for the big panel, swipe it up to close JARVIS, or hold it, drag it down and drop it on the ✕.
- **A clear new voice,** female or male: say "male voice on", "female voice on" or "next voice". It speaks natural Kannada too: just talk in Kannada, no mode is needed.
- **Learns from its mistakes:** say "no, I meant ..." and it remembers. "What did you learn?" lists the lessons, "forget the last lesson" removes one.
- **Fast:** apps and videos open while JARVIS is still speaking, and answers are prepared while you finish your sentence.
- When JARVIS explains something, the bar grows into a picture card with the steps.
- Your own names: tap the small settings icon in the dashboard. Name it Ultron and say "Hey Ultron". "Hey Jarvis" always works too.
- Opens apps, sends WhatsApp messages, calls people, sets alarms and reminders, plays YouTube and skips ads.
- Back, home and recent apps by voice. Page summary. A dashboard inside the app ("open dashboard").
- Your own orders go out at once. It asks "Which one?" only when two contacts fit.

**Tasks with several steps**
- "Open settings and search for battery": it looks at the screen, does one step, checks, then does the next. Say "stop" at any time.
- Payments and deleting are left to you.

**Five agents** ([how they work](docs/AGENTS.md))
- A router sends each sentence to the right helper: phone and car control (works offline), camera ("What is in front of me?"), deep thinking and code, private memory ("Take me there").

**It knows its owner**
- It learns your voice and face once, then obeys only you. "Guest mode on" lets everybody use it; only your voice can change that.
- This is a light lock: a recording, a very similar voice or a good photo could fool it. It needs Android 13 or newer; older phones work without the lock.

**Together with your laptop**
- **Calls people for you:** "Call my mother and tell her I will come late." JARVIS calls her on WhatsApp, says it is your AI assistant, gives your message, listens, and calls you back with the answer. If she does not pick up or cuts the call, it sends her your message on WhatsApp.
- **Calls you** when a job on the laptop is finished: two times, 45 seconds each. If you do not pick up or press Decline, it writes to your own WhatsApp chat.
- **Connect by scanning:** tap the settings icon, then **Connect laptop**, and scan the code that JARVIS shows on the laptop. The first phone becomes the owner; each code works once. Another phone, or JARVIS on a new computer, needs your **Allow** on this phone.
- **They talk to each other:** "Discuss with my laptop if I should study now or later." Phone and laptop each think for themselves, Number Three gives the verdict, and you get a call with the result.
- **Number Three:** when the laptop is guarded and somebody comes, it calls this phone.
- **Calls from this phone too:** "Call my friend from my phone and tell him I will be late." It calls on WhatsApp quietly, says it is your AI assistant, talks, and then calls you with the answer. This needs the JARVIS accessibility switch and has been tried on one Samsung phone so far.
- "Tell my laptop to ...", "call my laptop", "show me my laptop's screen" (live screen and camera).

For calls made by the laptop, the laptop must be on and unlocked, linked with the phone, with WhatsApp Desktop signed in and VB-CABLE installed. Everything else works without a laptop.

Please tell people that an AI assistant may call or text them for you.

## Privacy
Your voice and face prints stay on your phone. The sound of your commands goes to the phone's speech recognizer (Google) to be turned into words. Your questions go to Google Gemini. The words on your screen go to Gemini only while JARVIS does a task with several steps, or when you ask about the screen. Replies go to Google Gemini or ElevenLabs to be spoken; without them, the phone's own voice speaks. When JARVIS hears that you spoke another language, it sends that one sentence to Google once more to understand it. Messages to your laptop are locked with your own key and travel through the free relay ntfy.sh, with ntfy.adminforge.de as a spare.

## What is in this repository
- `src/` and `res/`: the app source (Java) and resources (icons, layouts).
- `AndroidManifest.xml`: app settings. Version name is 1.13.
- `build_apk.sh`: builds the APK without Gradle (aapt2, javac, d8, zipalign, apksigner).
- `assets/speaker.onnx`: an open speaker model (WeSpeaker CAM++), used to check the owner's voice.
- `assets/jarvis/`: the dashboard page, robot pets, and the open face models (OpenCV Zoo YuNet and SFace) for "learn my face". A face print stays only on the phone.
- `assets/face/`: the same two face models, used by the owner lock.
- `libs/sherpa/java/`: the sherpa-onnx Java wrapper.
- `libs/zxing/`: ZXing core 3.5.3 (Apache License 2.0), which reads the code from the laptop. See [credits](docs/CREDITS.md).
- `libs/face/`: ONNX Runtime 1.32 for Android (MIT licence), which runs the face models. Its library file is renamed so it can sit beside the one from sherpa-onnx.

## Not in this repository (you add these yourself)
- `libs/sherpa/jniLibs/`: native libraries from sherpa-onnx (release v2.0.4, `sherpa-onnx-v2.0.4-android.tar.bz2`). Put them in the same folders as the tar contents.
- A signing key `jarvis-key.jks` and its password file. Create your own with `keytool` and keep it private.

## Build
Run `bash build_apk.sh` from this folder. The build needs the Android build tools and an Android platform jar (see the paths at the top of the script).

## Keys
The Gemini and ElevenLabs API keys are typed into the app's setup screen and stored only on the phone. They are never in this repository.

## Screenshots
- `screenshots/1_panel_listening.png`: the JARVIS panel while it listens (dotted sphere, words shown).
- `screenshots/2_floating_orb_over_home.png`: the floating ball over the home screen.

## Wallpaper
- `wallpaper/JARVIS_wallpaper.png`: the wallpaper used with JARVIS (1080x2400).

## How to install JARVIS on your phone
1. On the phone, allow installing apps from unknown sources (Settings, then Apps or Security). Only for this file.
2. On the phone, tap [Download JARVIS.apk](https://github.com/shreyas66664mech/JARVIS.siri/releases/latest/download/JARVIS.apk). (Or build it yourself, see **Build** above.)
3. Open the downloaded `JARVIS.apk` and tap **Install**.
4. Open **Assistant** from the home screen. Read the 8 sentences, then look at the front camera and turn your head a little to each side.
5. Allow the microphone, the overlay (drawing over other apps), and accessibility when asked.
6. On the setup screen, type your name, your Gemini API key, and your ElevenLabs API key. Tap **Save and start JARVIS**.
7. Say "what time is it" to test. Say "female version" or "male version" to change the voice.

For skipping ads, alarms off and tasks on the screen, switch on **JARVIS auto send** in Settings, Accessibility.

## Thanks
The step-by-step way of working is inspired by [Opensky](https://github.com/saadkamal/opensky) (MIT licence). The ideas for some of the features came from [Mark LVIII](https://github.com/FatihMakes/Mark-LVIII); the code here is JARVIS's own.

To remove JARVIS, uninstall **Assistant** like any other app.
