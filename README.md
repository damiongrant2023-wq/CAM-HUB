# CAM HUB

A local-network camera discovery prototype for Android.

## Features

- Native Jetpack Compose dashboard
- ONVIF WS-Discovery (UDP multicast, port 3702)
- SSDP discovery (UDP multicast, port 1900)
- Live playback for camera-provided RTSP, HLS, DASH, and HTTP video stream URLs
- Minimum Android 8.0 (API 26)
- Compile SDK 35

Live playback uses the stream URL and credentials supplied by the camera owner.
The app does not discover credentials, bypass camera authorization, or connect
to proprietary cloud services. Cameras that only work through a vendor app need
an authorized vendor integration or must expose a compatible stream.

## Build on GitHub

1. Create a public repository named `CAM-HUB`.
2. Upload the contents of this folder, including `.github`, to the repository's `main` branch.
3. Open **Actions** and run **Build CAM HUB APK**.
4. Download `CAM-HUB-debug-apk`, extract it, and install `app-debug.apk`.

## Important limits

Discovery does not provide camera video or bypass account authorization. Cloud-only cameras, hidden protocols, and password-protected feeds require their manufacturer integrations and secure one-time authorization.
