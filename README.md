<p align="center"><img src="docs/images/hero.png" alt="Milo, an old phone that helps the family remember. A phone with a face, three reminders and a Mac mini in morning light, on a sky blue background." width="100%"></p>

# Milo

Milo is an old Android phone turned into a small household robot. He has a face, listens when you say "Hey Milo", recognizes the people you teach him, and helps the family remember things: breakfast, the fish, the recycling. A computer at home runs the AI model.

I built him with an unused Galaxy S9+ and a Mac mini, for a real kitchen. This repository is version 1: the basics that worked, ready for you to change.

**[See the demo video](docs/demo.mp4)** · [How it works](#how-it-works) · [Run it](#run-it) · [Make it yours](docs/customize.md) · [Privacy](docs/privacy.md)

[![The web demo: Milo answers, calls three people at seven, and the calendar follows](docs/images/demo.gif)](docs/demo.mp4)

<sub>The web demo, with an invented family and scripted answers.</sub>

## What he does

- **Has a face.** The eyes blink, breathe, follow people and change mood, at 60 frames per second on a phone from 2018.
- **Listens and acts.** "We're out of milk", "set a timer for ten minutes", "remind Mia to feed the fish at seven". A model picks the tool and the phone runs it.
- **Reminds at the right time.** He calls the person by name, shows one big Done button per person, repeats once, and then stops.
- **Recognizes who came in.** Face recognition runs on the phone and keeps numbers, never photos.
- **Answers questions.** About the world from an offline encyclopedia, about the weather from a forecast.
- **Has a family site.** A calendar at `http://milo.local`, for the home network, with a PIN.

He speaks English only.

## How it works

![How Milo works: the phone hears a sentence, sends it with its list of tools to the Mac mini, a local model picks a tool, the phone runs it and answers. The family site also lives on the Mac mini. Only the weather, and maybe speech recognition, use the internet.](docs/images/data-flow.png)

1. Someone talks to the phone. Android turns the speech into text.
2. The phone sends the text to the Mac mini, with the list of tools it offers.
3. A local model, through [Ollama](https://ollama.com), decides which tool fits.
4. Tools about the list, reminders and timers run on the phone. Weather, encyclopedia, stories and memory run on the Mac mini.
5. Milo says he did something only after the tool confirms it.

Reminders don't depend on the AI. Plain rules decide when to call, on the phone, even if the Mac mini is off. More in [docs/architecture.md](docs/architecture.md).

## Run it

Start with the first one; each step needs a bit more.

### 1. See it in the browser

```sh
git clone https://github.com/hebertporto/milo.git
cd milo
python3 -m http.server 8000
```

Open <http://localhost:8000/demo/>. It has Milo's face, the real family site and an invented family. No AI runs there.

### 2. Try the real family site

You need [Go](https://go.dev/dl/) 1.27 or newer.

```sh
cd server
go run . demo
```

Open <http://127.0.0.1:8080> and choose any PIN. It is the real program and database, with an invented family, and everything is erased when you stop it.

### 3. Put Milo in your house

You need:

- a phone with Android 10 or newer and a 64-bit ARM processor. I only tested on a Galaxy S9+;
- a Mac that stays on. Mine is a Mac mini M4 with 16 GB;
- about 11 GB free on the Mac, for the model and the encyclopedia;
- Go, JDK 17 or newer and the Android SDK (platform 36).

**On the Mac**, this installs Ollama if it is missing, downloads the model and the encyclopedia, starts the program and tests it:

```sh
bash server/mac/package.sh
bash server/mac/install.sh
```

At the end it shows a code with 8 numbers, valid for 10 minutes.

**On the phone**, connected by USB with debugging on:

```sh
cd android
./gradlew :app:assembleRelease
adb install app/build/outputs/apk/release/app-release.apk
```

Hold Milo's face, open Settings, then Home computer, and type the code. Then add the family's faces in the same screen, and the reminders at `http://milo.local`.

To take the program off the Mac: `bash server/mac/uninstall.sh`. The family's tasks stay.

Without a signing key of your own, the build uses your machine's debug key. That is fine to try, but create a key before daily use: Android only updates an app signed with the same key. See [docs/customize.md](docs/customize.md#sign-the-app).

## What worked, and what did not

**Worked**

- Splitting the work. The phone keeps the face, the lists and the clock, so a slow or dead computer never breaks a reminder.
- Letting the model choose tools instead of matching phrases. Fixed phrases remain only as a backup.
- Checking the model with plain code. It once said a timer was running when it was not. Now an answer that promises something without calling a tool is refused.
- Calling twice and stopping. A robot that insists gets ignored.
- `gemma4:e4b` on the Mac mini. It chose the right tool in 29 of 30 test requests, and short answers took from one to a few seconds.

**Still hard**

- The wake word. In the computer tests, it answered about 8 in 10 synthetic calls and got it wrong about once every 7 hours of other people's speech. The version that answers to just "Milo" is wrong more often, so it only listens when a face is in view. It was not measured with many real voices.
- Children's speech. Android's recognizer mishears them, and the model has to guess.
- Children's faces. The recognition limits were measured with public photos of adults.
- Heat. An old phone with the camera and the screen always on gets warm, so Milo lowers the work as the temperature goes up.
- Mac restarts. If the disk is encrypted, the program only comes back after someone logs in.

## What is where

```
android/     the phone app (Kotlin, Compose)
  olhos/     the face: springs, blinks, moods
  rostos/    rules for recognizing people
  conversa/  what he understands, decides and remembers, without Android
  voz/       ears, voice and "Hey Milo"
  app/       screens, camera and the connection with the computer
server/      the program of the home computer (Go) and the family site
  site/      the calendar, in plain HTML, CSS and JavaScript
  mac/       installer
demo/        the web demo
docs/        architecture, customization, privacy, glossary
```

Milo was born in a Portuguese-speaking house, so names in the code are in Portuguese. Comments, screens and commands are in English, and the [glossary](docs/glossary.md) translates the names that matter.

## What comes next

- Tasks created by voice also showing up on the family site.
- A 3D-printed body. It is designed but not printed yet, so it is not here.
- Calendar and messaging connections.

Ideas and fixes are welcome: see [CONTRIBUTING.md](CONTRIBUTING.md).

## License

The code is [MIT](LICENSE). The "Hey Milo" model files are **CC BY-NC-SA 4.0, non-commercial**, because of the models they were built on. Other parts have their own terms, all listed in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

Milo reminds; he does not take care of anyone. Don't rely on him for medicine, safety or watching a child.
