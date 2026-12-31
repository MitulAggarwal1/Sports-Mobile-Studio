# Android controller

The Compose app discovers and provisions two cameras, assigns face-on and down-the-line roles, requests local recordings and downloads the pair. Review maps a face-on candidate window into each file. Demo mode provides a camera-free entry point.

Use SDK 36, JDK 17 or a compatible newer JDK and the Gradle wrapper in this directory. Set your Android SDK location privately. Build the app and run the host tests with the commands in the [build guide](../docs/reproduction.md). For hardware operation, discover your Pi pair or configure their LAN endpoints. Each setup network requires its own passphrase. [Capture coordinator](app/src/main/java/com/golfcam/app/data/RestCameraRepository.kt) · [Two-camera tests](app/src/test/java/com/golfcam/app/data/RestCameraRepositoryTest.kt) · [Swing verifier](tools/swing_verifier/README.md)
