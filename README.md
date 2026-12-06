# Climber AI

Climber AI is an Android prototype exploring on-device visual learning for **Getting Over It**.

## Current milestone: 0.1 foundation

- User-consented live screen capture with Android MediaProjection.
- AccessibilityService gesture control, gated by the detected target-game package.
- Game Lock: leaving the detected game stops the session. System UI is tolerated for notification actions, but gestures are suspended there.
- A compact neural policy (96 grayscale inputs → 16 hidden neurons → 8 gesture choices).
- Private SQLite experience log (bounded to 12,000 examples) and model weights saved in app-private preferences.
- Reward and penalty actions in the ongoing notification. This first prototype uses human feedback; automatic progress/fall recognition is not implemented yet.

This is a foundation, not a finished autonomous player. It is designed to verify the Android permissions, screen pipeline, package lock, touch pipeline, and persistent learning storage before adding reliable visual progress recognition and more capable reinforcement learning.

## Build

GitHub Actions builds a debug APK with Android Gradle Plugin and Java 17. Download the **Climber-AI-debug-apk** artifact from the workflow run.

## First-run steps

1. Install the debug APK.
2. Open Climber AI and enable its accessibility service in Android Settings.
3. Start screen capture and approve Android's screen-sharing prompt.
4. Tap **Detectar juego** and switch directly to Getting Over It.
5. Confirm the detected package in the Climber AI notification.
6. From the notification, tap **Aprender** to begin, then use **+1 progreso** or **-1 caída** to provide feedback. The same notification has pause and stop actions.

The app does not read text, contacts, messages, or other app content. It stores only reduced grayscale visual features, action/reward records, and model weights. Full screen frames are processed in memory and are not written as image files.

## Storage and permissions

The learned weights and replay records live in the app's private data directory, not in Android's disposable cache. Android still requires the screen-capture approval each time a new MediaProjection session is started; the accessibility service remains enabled until disabled in Android Settings.

## Safety and limitations

Android requires explicit user approval for screen capture and explicit enablement of the accessibility service. Gesture injection is gated by the exact package captured as the target game. Switching to another app stops the session; System UI temporarily suspends gestures so notification actions remain usable.

The first policy is a very small neural network trained with direct human reward feedback. It does **not** yet identify the character, measure climbing height, detect falls, listen to game audio, or learn autonomously from a visual progress reward. Those are follow-up milestones. Keep the phone attended while experimenting; this prototype does not guarantee game completion.
