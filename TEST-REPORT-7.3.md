# NovaFlow 7.3 verification
Source fixes: widget picker duplicate requests and invalid results, duplicate widget IDs, widget height bounds, stale return animation, finite backup floats, backup coverage for newer settings.
Local environment: Java and Kotlin available; Android SDK, Gradle, adb and emulator unavailable. Google SDK download failed DNS resolution. No Android compilation or runtime tests executed.
CI workflow added for debug APK, lint and unit-test task; no unit tests currently supplied and workflow not executed here.
Device checks required: cold launch, home role, launch/return, widget cancellation/rotation/removal, notification reply, backup round trip, wallpaper, performance profiles, memory and battery profiling. No guarantee of crash-free operation.
