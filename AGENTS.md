# Android verification

Run Gradle from `wienerlinien`. Read `sdk.dir` from `local.properties` when `adb` is missing from PATH. A build SDK can lack the emulator and system image. Check for both before listing virtual devices.

On Android 14, Launcher3 can block the initial widget configuration activity. Verify that a newly placed widget stays on the home screen and opens setup when tapped. For alarm dialogs, check that the reminder options are visible. Android hides list choices when a dialog also sets a message.

In map view receiver blocks, Android View.overlay can shadow a Kotlin property named overlay. Give stopOverlay an explicit StopMapOverlay type so Kotlin can also resolve callbacks that refer to it.
