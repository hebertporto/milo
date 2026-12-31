# Architecture

![How Milo works](images/data-flow.png)

## Who does what

| | Phone (`android/`) | Home computer (`server/`) |
| --- | --- | --- |
| Keeps | faces, shopping list, spoken tasks, timers, a copy of the calendar | calendar, a week of conversations, encyclopedia, chosen model |
| Decides | when to speak, who is there, whether it was called | what a sentence means and which tool to use |
| Fails to | the last calendar it received and simple phrase rules | nothing: the phone goes on alone |

## A sentence, step by step

1. `voice/Wake.kt` listens for "Hey Milo" on the phone while he is awake. A tap on the face does the same.
2. `voice/Ear.kt` uses Android's speech recognizer and gets text.
3. `app/HomeClient.kt` sends the text to `POST /talk`, with the tools of `conversation/src/main/resources/milo/tools.json` and what the model may need: today's date, whether a stranger is in view.
4. `server/agent.go` asks the model. If the chosen tool belongs to the computer, it runs there. If it belongs to the phone, the answer brings the call back.
5. `conversation/Conversation.kt` runs the tool and works out dates. The phone reports the result, and the model or a fixed phrase words the reply.
6. `server/promise.go` refuses a reply that promises something no tool did. `server/check.go` refuses numbers and names that are not in the encyclopedia passages.
7. `voice/Speech.kt` speaks with Android's voice, and the mouth follows.

The first sentence after "Hey Milo" goes marked as unsure. If the model finds it was not meant for him, he says nothing and the text is not kept.

## A reminder, step by step

1. Someone saves a task on the family site. `server/tasks.go` writes it to SQLite.
2. The phone always has a `GET /wait` open. The server answers it when something changes, and the phone fetches `GET /calendar`.
3. `conversation/HomeDay.kt` decides with the clock alone: call at the time, repeat once, stop after the deadline, remind once more later if the person shows up.
4. `app/DayOverlay.kt` shows up to three Done buttons, and `app/DayMail.kt` sends what happened to `POST /events`. Each event has its own id, so sending it twice does not count twice.

A task is the rule. Each day gets a copy of it, so changing a task does not change the past.

## Connection between phone and computer

- `milo pair` creates a code valid for 10 minutes. With it, the phone receives its own key.
- From then on the phone only talks to the certificate it saw when pairing, over HTTPS, and only to addresses of the local network.
- The family site is separate: port 80, home network only, with a PIN. It is plain HTTP, so anyone who can spy on your Wi-Fi could read it.

## The face

`eyes/` has no Android in it. Every feature is a spring with its own frequency and damping (`Spring.kt`), a mood is a set of targets (`Mood.kt`), and `Face.kt` adds blinks, glances and breathing. `app/FacePainter.kt` draws it. `demo/face.js` is the same face in JavaScript, and a good place to try ideas quickly.

## Tests

```sh
cd server && go vet ./... && go test ./...
cd android && ./gradlew test :app:testReleaseUnitTest
```

They need no phone, Mac or model. To measure a real model, with Ollama running: `MILO_MODEL=gemma4:e4b MILO_DATA="$HOME/Milo home" go test -run ChildQuestions -v -timeout 20m .`

On the phone, `adb logcat -s MiloVoice` shows listening, `MiloFaces` shows faces and `MiloFrames` shows frame times.
