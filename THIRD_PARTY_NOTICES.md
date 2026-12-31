# Third-party notices

The code of this repository is under the [MIT license](LICENSE). The files and services below have their own terms.

> **The "Hey Milo" model files are for non-commercial use.** They come from openWakeWord's pre-trained models (CC BY-NC-SA 4.0). To use Milo commercially, remove them or replace them with a wake word you have the rights to. Everything else keeps working: tapping the face also starts a conversation.

## Files in this repository

| File | From | Terms |
| --- | --- | --- |
| `android/voz/src/main/assets/chamado-mel.onnx`, `chamado-som.onnx` | [openWakeWord](https://github.com/dscripka/openWakeWord) (the embedding model started at Google, under Apache 2.0) | [CC BY-NC-SA 4.0](https://creativecommons.org/licenses/by-nc-sa/4.0/), see `LICENCA-openwakeword.txt` beside them |
| `android/voz/src/main/assets/chamado-milo.bin`, `chamado-nome.bin` | Trained for this project on top of the models above, with synthetic voices (Piper), [FLEURS](https://huggingface.co/datasets/google/fleurs) (CC BY 4.0), [Speech Commands](https://huggingface.co/datasets/google/speech_commands) (CC BY 4.0), [ESC-50](https://github.com/karolpiczak/ESC-50) (CC BY-NC 3.0) and [MS-SNSD](https://github.com/microsoft/MS-SNSD) noise | CC BY-NC-SA 4.0 |
| `android/app/src/main/assets/sface.onnx` | SFace, [OpenCV Zoo](https://github.com/opencv/opencv_zoo) | Apache 2.0, see `LICENCA-sface-e-opencv.txt` |
| `android/app/src/main/assets/yunet.onnx` | YuNet, [libfacedetection.train](https://github.com/ShiqiYu/libfacedetection.train), through OpenCV Zoo | See `LICENCA-yunet.txt` |
| `server/site/figtree.woff2` | [Figtree](https://github.com/erikdkennedy/figtree) | SIL OFL 1.1, see `OFL-figtree.txt` |
| `demo/fonts/geist.woff2` | [Geist](https://github.com/vercel/geist-font) | SIL OFL 1.1, see `OFL-geist.txt` |
| `docs/images/source/hero-base.jpg` | Generated for this project with OpenAI image generation, through Codex | The phone in it is illustrative, not the real device |
| `android/gradle/wrapper` | Gradle | Apache 2.0 |

## Downloaded when you build or install

- Android: AndroidX, Jetpack Compose and CameraX (Apache 2.0), OpenCV (Apache 2.0), ONNX Runtime (MIT).
- Server: [modernc.org/sqlite](https://gitlab.com/cznic/sqlite) (BSD 3-Clause) and its dependencies, listed in `server/go.sum`.
- [Ollama](https://github.com/ollama/ollama) (MIT) and the model you choose, each model with its own terms.
- The encyclopedia is [Simple English Wikipedia](https://simple.wikipedia.org), under CC BY-SA. `milo library` downloads it from TensorFlow Datasets.
- The forecast comes from [Open-Meteo](https://open-meteo.com) (data under CC BY 4.0; its free service is for non-commercial use).

Samsung Galaxy, Android, Mac mini and Google are trademarks of their owners, who have no relation to this project.
