# TEST_Wisper

A minimal Android Kotlin app that listens for and displays:

> The reference letter lay between Maya’s elbow and a cup of cold tea

It uses local inference with whisper.cpp and the multilingual Base model (`ggml-base.bin`, about 142 MiB). The model is included in the APK and copied to private app storage on first use; the app does not download the model at runtime.

## Build

Open the project in Android Studio or run:

```sh
bash gradlew :app:assembleDebug
```

The build downloads the multilingual Base model and verifies its SHA-1 before packaging; the native build also fetches whisper.cpp, so a first build needs network access. Install `app/build/outputs/apk/debug/app-debug.apk`, grant microphone access, and tap **Recognize phrase**. Recording stops after 2 seconds of silence or 20 seconds total; tap **Stop** to finish earlier. The recognized text appears on screen.
