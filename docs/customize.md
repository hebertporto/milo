# Make it yours

## Without touching code

| To change | Do this |
| --- | --- |
| People, colors, reminders, days off, sleep hours, how much he insists | The family site, `http://milo.local` |
| Faces, hello, "Hey Milo", opening with the phone | Hold Milo's face, then Settings |
| City of the forecast | `milo place "Halifax, Nova Scotia"` |
| AI model | `milo model NAME [MINUTES IN MEMORY]`, after `ollama pull NAME`. It must support tools |
| See or erase conversations | `milo conversations`, `milo forget` |
| Forgotten site PIN | `milo pin reset` |

On the Mac, the program is in the `Milo home` folder: `"$HOME/Milo home/milo" conversations`.

## With code

**Personality.** The instructions to the model are in `agentPrompt`, in `server/agent.go`. Fixed lines are in `android/conversation/.../Phrases.kt`.

**Face.** Try it first in `demo/face.js`: `NEUTRAL` holds the shape and color, `MOOD` holds each mood. The same numbers live in `android/eyes/.../Mood.kt`.

**A new tool on the computer** (home automation, a school menu, a bus schedule):

1. In `server/agent.go`, add an entry next to `weather`: a name, a description of when to use it, the arguments and the function.
2. Say what it does in `server/skills.go`, so he knows he can.
3. Add a request to `server/agent_test.go`.

The description matters most. Write when to use the tool, with the words people say at home.

**A new tool on the phone.** Describe it in `android/conversation/src/main/resources/milo/tools.json` and run it in `Conversation.kt`, where the others are.

**When to call.** The rules are in `android/conversation/.../HomeDay.kt`, and the tests in `HomeDayTest.kt` read like a list of situations. If you change the rules, change `demo/milo.js` too.

**Another language.** Text is still spread over the code: `English.kt`, `Phrases.kt`, the instructions in `agent.go` and the site. The wake word also needs new training.

**Another wake word.** `Detector.kt` runs openWakeWord's audio models and a small network on top, saved in `wake-milo.bin`. The training scripts were experiments and are not here. To train your own, start from [openWakeWord](https://github.com/dscripka/openWakeWord) and read the file format in `Detector.kt`. Check the license of the models and of the audio you use.

**Another computer.** The server also builds for Linux and Windows. What is Mac only: the installer, and the `milo.local` name. Elsewhere, start it with `milo serve` and type the address by hand on the phone and in the browser. I have not used it that way at home.

## Sign the app

Android only updates an app signed with the same key. Create one and keep a copy somewhere safe:

```sh
cd android
keytool -genkeypair -keystore milo.jks -alias milo -keyalg RSA -keysize 4096 -validity 10000
```

Then create `android/signing.properties`:

```properties
storeFile=milo.jks
keyAlias=milo
password=the password you chose
```

Git ignores both files. Never publish them.

If you will distribute your own version, choose your own application id first: `./gradlew :app:assembleRelease -PmiloApplicationId=com.example.milo`.
