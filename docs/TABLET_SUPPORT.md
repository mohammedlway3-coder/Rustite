# Android phone and tablet support

Rustite targets Android phones and tablets. The interface uses native Android activities and resizes with the available window space.

## Browser engines

Rustite uses two rendering engines for different parts of the app:

- **Regular browser tabs:** Mozilla GeckoView, hosted by the native browser shell in `.MainActivity`.
- **Void website cards:** Android System WebView, hosted by `.VoidActivity`.

These are intentionally different execution contexts. When reporting a site compatibility problem, specify whether it happened in a regular browser tab, a Void website card, or both.

## Android compatibility

- Minimum supported Android version: Android 8.0 (API 26).
- Target SDK: 35.
- Compile SDK: Android 37.2.
- Java/Kotlin bytecode target: JVM 17.
- CI uses JDK 17, Gradle 9.6.0, Android SDK platform 37.2, and Build Tools 37.0.0.

## Window and device behavior

The browser and Void activities are declared resizable. Android may place Rustite in multi-window or split-screen layouts, and the app should use the available window dimensions rather than assume a fixed phone-sized viewport.

This document describes the current platform configuration. It is not a claim that every screen has completed tablet-specific usability testing. Report layout problems with the device model, Android version, orientation, and whether the issue occurs in Browser or Void.
