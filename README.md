# Climber AI

Climber AI is an Android prototype that experiments with on-device reinforcement learning for **Getting Over It**.

## Current milestone: 0.1 foundation

- User-consented live screen capture with Android MediaProjection.
- AccessibilityService gesture control, gated by the detected target-game package.
- Game Lock: leaving the detected game stops the capture/learning session. System UI may be opened for notification actions, but gestures are disabled there.
- A small on-device linear action-value model and private SQLite experience log.
- Reward and penalty actions in the ongoing notification. This first prototype uses human feedback; automatic progress/fall recognition is not implemented yet.
- Model weights and experiences are stored in the app's private data, not the disposable cache.

This is a foundation, not a finished autonomous player. The first build verifies screen capture, package locking, controlled gestures, and persistent learning data before adding reliable visual progress recognition and a stronger neural model.

## Build

The GitHub Actions workflow builds a debug APK with Android Gradle Plugin and Java 17. Download the **Climber-AI-debug-apk** artifact from the workflow run.

Local command (with Android SDK installed):

```bash
gradle assembleDebug
```

## First-run steps

1. Install the debug APK.
2. Open Climber AI and enable its accessibility service in Android Settings.
3. Start screen capture and approve Android's screen-sharing prompt.
4. Tap **Detectar juego** and switch directly to Getting Over It.
5. Once the game is locked, start learning.
6. Use the notification's **+1** / **-1** actions to reward progress or penalize a fall. The notification also has a stop action.

The app does not read text, contacts, messages, or other app content. It stores only reduced grayscale visual features, action/reward records, and model weights. Screen frames are processed in memory and are not saved as images.

## Safety and limitations

Android requires explicit user approval for screen capture and explicit enablement of the accessibility service. Gesture injection is gated by the exact package captured as the target game. Switching to another app stops the session; System UI temporarily suspends gestures so notification actions remain usable.

This is experimental software. Keep the phone attended while learning, and use the stop action if behavior is unexpected. The prototype does not guarantee that it can complete the game.
