# JARVIS phone app: the five agents

Part of version 1.13. Everything runs inside the JARVIS app.

## How a sentence travels

```
you speak -> speech to words -> owner check -> laptop order? -> ROUTER (on the phone, a few milliseconds)
                                                                  |
   +-----------+------------+--------------+-----------+----------+-----------+
   | edge      | vision     | deep         | memory    | parallel | talk      | chat
   | the phone | the camera | long thinking| what I    | two jobs | phone a   | old commands, then
   | itself    |            | code,research| know      | at once  | person    | the quick Gemini model
   +-----------+------------+--------------+-----------+----------+-----------+
                                                                  |
                                    SPEAK: one or two short sentences -> voice; long text -> screen
```

| Agent | File | Needs internet | Example |
|---|---|---|---|
| 1 Router | `Router.java` | no | "Volume 40 and what's the weather" runs both jobs together |
| 2 Phone and car | `Edge.java` | no | "Set brightness to 40", "Turn on Wi-Fi", "Car mode on" |
| 3 Camera | `Vision.java` | yes | "What is in front of me?", "Read this bill" |
| 4 Deep thinking | `Deep.java`, `Web.java` | yes | "Write a Python program that...", "Compare ... and ..." |
| 5 Memory | `Memory.java` | no | "Remember that my office is at ...", "Take me there" |

Shared parts: `Cloud.java` (the one place that calls the AI provider), `Speak.java` (voice rules), `Net.java` (is there internet?).

## Routing rules

1. Follow-ups are filled in first: "take me there" becomes "navigate to Mysore Palace", "call her" becomes "call Amma".
2. The first match wins: phone command, call a person, two jobs, camera, deep thinking, memory, the older commands, quick Gemini.
3. Urgency: 2 = emergency, 1 = do it at once, 0 = may think.
4. Two jobs run together only when at least one is a quick phone job and the other is a phone job or a question.
5. Free wording is caught by the quick Gemini model. It can choose the same agents by meaning (`Router.ACTIONS`, `Router.byMeaning`).
6. When deep thinking fails, the quick model answers instead.

The router's decision looks like this:

```json
{"agent": "edge", "urgency": 1, "ms": 0.8,
 "command": {"tool": "set_brightness", "args": {"percent": 40}}}
```

## Phone commands (JSON)

The full schema is in `assets/agents/tools.json`. `Edge.check()` refuses an unknown command, a missing or wrong value, or a value out of range.

| Command | Values | What Android does |
|---|---|---|
| `wifi`, `bluetooth` | `on`: true/false | opens the phone's own switch; JARVIS taps it when "JARVIS auto send" is on |
| `set_brightness` | `percent`: 0 to 100 | `Settings.System.SCREEN_BRIGHTNESS` |
| `change_brightness` | `by`: -100 to 100 | the same |
| `set_volume` | `percent`: 0 to 100 | `AudioManager.setStreamVolume` |
| `ringer` | `mode`: normal, vibrate, silent | `AudioManager.setRingerMode` |
| `car_mode` | `on`: true/false | one short sentence, big letters, screen stays on, "Hey Jarvis" on |
| `emergency` | `number`: 112, 100, 101, 102, 108 | `Intent.ACTION_DIAL`; you press the green button |

Alarms, timers, torch, music, opening apps, maps and calls were already offline commands. They stay in `Brain.local()`.

## Answers from the cloud agents (JSON)

```json
{"spoken": "at most two short sentences", "details": "full text for the screen", "code": "only when asked", "place": "for take me there"}
{"spoken": "what the camera sees", "text": "every readable word", "place": "a place on a sign"}
```

## Models

They use the owner's own free Gemini key. A Claude Pro plan has no key for apps, so it cannot be used here.
Tested on 28 December 2026 with this key: `gemini-3.5-flash-lite` with high thinking answers a hard question in about 5 seconds. The Pro and Gemini 4 models refused this key or timed out.
To use another provider, change only `Cloud.java`.

Weather comes from Open-Meteo, news from Google News, knowledge from Wikipedia. They need no key and get only the topic or city.

## Without internet

- Works: phone commands, alarms, music, opening apps, memory, normal calls, and the phone's own voice.
- Speech is understood by the phone itself (English India is installed on this phone).
- A question is saved. Later say "Answer my saved question".
- Pictures and deep thinking need the internet; JARVIS says so in one sentence.

## Voice rules

The answer comes first. At most two sentences, one in car mode. No lists, links, symbols or code aloud. "Tell me more" reads the rest.

## Privacy and safety

- Memory is a private database on the phone (`memory.db`). It is not in Google's backup. Only the few notes that fit a question go to Gemini with it.
- Passwords, PINs, OTPs, and card, account and Aadhaar numbers are not saved.
- Guests cannot use the memory, the camera or car mode.
- The camera takes one picture, only when asked. It is sent to Gemini and not saved. JARVIS does not name people from their faces.
- "Delete your memory" empties it.
- The camera answer takes a few seconds and can be wrong. It is not a driving safety system.

## Not included

- Android Auto or the car's own screen. Car mode is a big, simple view on the phone.
- Switching Wi-Fi or Bluetooth silently. Android has not allowed that to normal apps since Android 10 (Wi-Fi) and 13 (Bluetooth).

## Tests

`backups/power_tests/t_phone_agents.py` on the laptop, with the phone on USB. It only asks what JARVIS would do, and uses a separate test memory.
Groups: `edge memory guest cloud deep offline old`.
