# ATLAS implementation status

## Foundation delivered
- Independent Android application ID: `pl.atlas.app`.
- ATLAS MASTER chat screen and specialist-agent catalogue.
- OpenRouter provider preset with dynamic model catalogue discovery and `openrouter/free` default routing.
- API key encryption using Android Keystore AES-GCM.
- Android GitHub Actions debug APK build and artifact upload.

## Not yet complete
- Multi-agent task execution and autonomous hand-offs.
- Durable task/memory journal and recovery.
- Additional provider adapters and provider failover.
- Release signing, device installation checks, and release APK.

The repository is a development bootstrap, not yet a production-ready release.


## Offline translator — first implementation slice
- Added a dedicated Polish ↔ English translator screen in the ATLAS home menu.
- Integrated Google ML Kit on-device translation models. The app downloads the selected language-pair model over Wi-Fi; after successful download, translation is executed locally and does not send text to an ATLAS translation server.
- Added direction switching and explicit model/download status.
- Device target: Redmi A5 (3 GB physical RAM + 1 GB virtual memory); the translator does not load a separate large generative language model.
- Added local translation history (up to 100 entries) and a persistent favourites list; both remain on the device.
- Added OCR from a user-selected image using the bundled Latin ML Kit text-recognition model. OCR inference is on-device; the current UI imports an existing image and does not yet open the camera directly.
- Added optional on-device dictation through Android's on-device SpeechRecognizer (Android 12+), guarded by runtime microphone permission and system availability checks. It requires a compatible offline speech pack installed by the user; availability for Polish depends on the device's speech service.
- Added optional speech output using only installed TTS voices marked as not requiring a network connection. If no local Polish/English voice is installed, the app explains that rather than silently using an online voice.
- Not yet delivered: direct camera capture, an app-bundled speech model, and verification in airplane mode on the physical Redmi A5.
- Important runtime dependency: Google Play services must be present for ML Kit model management. First model download requires connectivity.
