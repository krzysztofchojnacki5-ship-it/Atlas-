# ATLAS Translator

Standalone Android application extracted from the translator implementation in the ATLAS workbench.

- Application ID: `pl.atlas.translator`
- Display name: ATLAS Translator
- Languages: Polish, English, German (all six directions)
- On-device translation through Google ML Kit after downloading the language models.
- Local history and favourites, OCR, optional device offline speech recognition and local TTS.

The first language-model download requires internet access and Google Play services. Offline dictation and speech output depend on locally installed Android speech packs/voices.

Build debug APK:
```bash
gradle --no-daemon :translator:assembleDebug
```
