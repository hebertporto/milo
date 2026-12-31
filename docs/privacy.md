# Privacy

Milo has a camera and a microphone in a home with children. This is what happens to the data.

| Data | Where it goes |
| --- | --- |
| Camera images | Used on the phone and thrown away. Never saved, never sent |
| Faces | Kept on the phone as numbers, never photos |
| Sound while waiting for "Hey Milo" | Analyzed on the phone and thrown away |
| **What you say after calling him** | **Goes to the speech recognizer of the phone, usually Google's, which may use the internet** |
| Text of what you said | Goes to the home computer. Kept there for 7 days, then erased |
| Reminders and history | On the home computer, with a copy on the phone |
| Location for the forecast | Rounded, sent to Open-Meteo |
| City name, when you set it | Sent once to Open-Meteo's search |

There are no accounts, analytics or servers of this project. The program refuses Ollama's cloud models.

What is worth knowing:

- Sensitive subjects are kept in the memory without the text of what was said.
- With someone he does not know in view, he does not read out lists or old conversations.
- To erase conversations: say "forget everything we talked about", or run `milo forget`.
- The family site uses plain HTTP with a PIN. It is meant for a home network you trust. Don't open it to the internet.
- The data on the computer is not encrypted by Milo. Turn on the disk's own encryption if you need it.
- Tell guests there is a robot with a camera. Consent from everyone at home matters, and so do your local laws.

Before opening an issue, remove names, addresses and conversations from logs.
