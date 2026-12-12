# MiTV diagnostics overlay fork

Local fork of [libai4hao/android-fps-overlay](https://github.com/libai4hao/android-fps-overlay), upstream revision `f2adb79c3a86a714e13f3efff8630561ab6229b5`.

The TV fork adapts the system overlay/window approach and separates privileged collection from presentation. Original phone-oriented `timestats` collection is not assumed to describe MStar video timing.

App ID: `local.mitv.diagnostics`. Device: Xiaomi Mi TV ES Pro86/alita, Android9/API28, root via `su 0`. The app must show API-reported refresh, HWC synchronization, DMS video rates and XC interrupt periods as separate measurements. It must not infer panel cadence from its own Choreographer callbacks.

Build: `./build.sh`; Linux SDK tools and Java are used, with no installation side effects. Signing key is local under ignored `build/`; retain it for updates. Backend and UI sources, root lifecycle/cleanup and live validation will be documented before delivery.

This checkout is a cleaned export: scope and intentional omissions are listed in [docs/EXPORT-NOTES.md](docs/EXPORT-NOTES.md).
