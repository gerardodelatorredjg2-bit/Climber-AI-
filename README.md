# Climber AI

Climber AI is an Android prototype exploring on-device visual learning for **Getting Over It**.

## Current milestone: 0.2.0

- User-consented live screen capture with Android MediaProjection.
- AccessibilityService gesture control, gated by the exact target-game package.
- Game Lock: leaving the game stops the session; system UI suspends gestures.
- Spatial-temporal visual encoder: 12x8 coarse luminance plus 16x12 luminance, frame difference, horizontal/vertical gradients, and red-green/blue-green chroma cues.
- Small on-device policy: 1,248 visual features → 24 hidden units → 8 gesture choices.
- Recent-action trajectory: manual reward/penalty is assigned across up to 24 recent decisions with a discount.
- Private SQLite experience log, bounded to 12,000 examples.
- JSON backup/restore for model weights, statistics, and experience records.
- Legacy 0.1 model weights are mapped into the new model's coarse-luminance input where possible.

This remains a learning prototype, not a pretrained autonomous player. It has not yet learned semantic object detection. Spatial gradients and temporal changes provide clues about scene structure and movement, but they do not reliably label the character, hammer, foreground, background, safe platforms, or falls. Manual feedback is still important.

## Build and download

GitHub Actions builds the APK. Without signing secrets it produces a debug APK. With a stable release keystore configured as repository Actions secrets, it produces a signed release APK.

## Updating without losing progress

Android permits in-place updates only when the new APK uses the same application ID and is signed with the same private signing key as the installed APK. Do not delete or lose the release keystore: it is needed for every future update.

For repeatable release updates, create a keystore once and add these GitHub repository Actions secrets:

- `ANDROID_KEYSTORE_BASE64`: base64 encoding of the JKS keystore file.
- `ANDROID_KEYSTORE_PASSWORD`: keystore password.
- `ANDROID_KEY_ALIAS`: key alias.
- `ANDROID_KEY_PASSWORD`: key password.

Never commit the keystore or passwords to the public repository. Keep a secure offline copy of the keystore. If no signing secrets are configured, Actions creates a debug APK signed with a temporary runner key; such builds are for testing and may require uninstalling a previous debug build before installing a later one.

## JSON backup and restore

Before reinstalling or switching signing identities:

1. Open Climber AI and pause learning.
2. Tap **EXPORTAR CEREBRO Y EXPERIENCIAS · JSON**.
3. Save the JSON file somewhere safe (cloud drive, USB, or another folder).
4. Install the new APK.
5. Open Climber AI and tap **IMPORTAR CEREBRO Y EXPERIENCIAS · JSON**.
6. Select the saved file.

The backup includes the neural weights, model statistics, and bounded experience history. The JSON schema 3 is versioned; a future app version must keep a compatible importer or provide a migration before changing the model architecture. Keep more than one copy of important backups.

## First-run steps

1. Install the APK.
2. Enable the Climber AI accessibility service in Android Settings.
3. Start screen capture and approve Android's screen-sharing prompt.
4. Tap **Detectar juego** and switch directly to Getting Over It.
5. Confirm the detected package in the Climber AI notification.
6. Tap **Aprender** in the notification. Use **+1 progreso** or **-1 caída** to provide feedback.

The app does not read text, contacts, messages, or other app content. Reduced visual features are processed in memory; full screen frames are not saved as image files.

## Limitations and safety

Android requires explicit user approval for screen capture and explicit enablement of the accessibility service. Gesture injection is gated by the exact game package. Keep the phone attended while experimenting.

The current visual encoder does not understand semantic concepts such as "this is the hammer" or "that platform is behind the player." It sees a compact spatial map and frame-to-frame changes. Robust object recognition, player/hammer tracking, automatic progress and fall detection, audio cues, and more advanced reinforcement learning remain future work. The prototype does not guarantee that it can complete the game.
