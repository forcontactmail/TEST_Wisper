# TEST_Wisper

A minimal Android Kotlin app that listens for and displays:

> The reference letter lay between Maya’s elbow and a cup of cold tea

It uses local inference with whisper.cpp and the multilingual Tiny model. On first use, the app downloads the approximately 75 MB model to private app storage and verifies its SHA-1 checksum. Recorded audio is processed on-device.

## Build

Open the project in Android Studio or run:

```sh
bash gradlew :app:assembleDebug
```

The native build fetches whisper.cpp and needs network access. Install `app/build/outputs/apk/debug/app-debug.apk`, grant microphone access, tap **Recognize phrase**, and say the sentence. The recognized text appears on screen.
