# Climber AI

Climber AI is an Android prototype exploring on-device visual learning for **Getting Over It**.

## Current milestone: 0.5.0

- User-consented live screen capture with Android MediaProjection.
- AccessibilityService gesture control, gated by the exact target-game package.
- Foreground-package tracking now records the first game-detection event and sends gestures on Android's main thread.
- Gesture diagnostics report whether Android accepted, completed, cancelled or blocked a touch.
- Scene analysis is rate-limited to one decision every 250 ms (up to 4 analysed frames per second, depending on device performance).
- Touch injection and support planning use the full display, from left to right.
- After 6 seconds without detected movement, the planner starts a held expanding spiral around the cauldron; it releases when progress is detected or after a 10-second limit, then verifies the result across later frames.
- Spatial-temporal visual encoder: 12x8 coarse luminance plus 16x12 luminance, frame difference, horizontal/vertical gradients, and red-green/blue-green chroma cues.
- Scene detection first uses colour cues, then falls back to grayscale geometry for the player/cauldron, radial edge continuity for the hammer, and high-contrast textured terrain. Different character/cauldron tints are not treated as different object classes.
- Video study mode imports a local video up to 3 minutes, samples it every 500 ms, stores bounded grayscale/edge fingerprints, and estimates upward/downward/lateral scene-motion episodes. Original videos and decoded frames are not retained.
- Video study is visual/motion pretraining: an ordinary recording does not expose the player's touchscreen contacts, so it cannot reliably infer the exact touch gesture behind every movement. Live play still validates its own touches through observed progress and feedback.
- Automatic rewards are limited to high-confidence estimated upward movement, stable support, and probable falls.
- Small on-device policy: 1,248 visual features → 24 hidden units → 8 gesture choices.
- Recent-action trajectory: rewards are assigned across up to 24 recent decisions with a discount.
- Similar-scene recall biases the policy toward actions that previously received positive feedback in visually similar coarse scenes.
- Private SQLite experience log, bounded to 12,000 examples, with state/action/reward records for replay and route-like movement memory.
- JSON backup/restore for model weights, statistics, and experience records.
- Legacy 0.1 model weights are mapped into the new model's coarse-luminance input where possible.

## Important vision limitations

Video study is a bounded visual/motion memory, not supervised imitation of hidden touchscreen inputs. It records grayscale and edge patterns plus coarse scene translation. The live planner still validates movement in the running game.

This is still a learning prototype, not a pretrained autonomous player. The player, hammer, platform, cliff, orientation and fall labels are heuristic estimates based on colour, edges and short-term motion. They are not a robust semantic object detector or a trained pose/orientation model. The game camera can move, lighting and scenery can resemble the player/hammer, and the estimates can be wrong. Automatic rewards are confidence-gated but may still be mistaken. The app cannot guarantee that it will complete the game.

The app processes reduced visual features in memory; it does not save full screen frames as image files. Keep the phone attended while learning.

## Build and signing

GitHub Actions builds the APK and verifies the APK signature with `apksigner`.

Without signing secrets, the workflow creates a **debug-signed APK** for testing. That APK is signed, but uses a temporary CI debug key and the package ID `com.climberai.debug`. A Play Store installer or Play Protect warning is not removed merely because an APK is signed: a self-signed/debug APK is not a Play-distributed app. Android may still require allowing installation from the app used to open the APK.

For repeatable release updates, create a keystore once and add these GitHub repository Actions secrets:

- `ANDROID_KEYSTORE_BASE64`: base64 encoding of the JKS keystore file.
- `ANDROID_KEYSTORE_PASSWORD`: keystore password.
- `ANDROID_KEY_ALIAS`: key alias.
- `ANDROID_KEY_PASSWORD`: key password.

Never commit the keystore or passwords to the public repository. Keep a secure offline copy of the keystore. Every future release update must use the same package ID and private signing key. A Google Play upload key/app-signing certificate is separate from a self-signed APK key; Play App Signing requires configuring the app in Play Console.

## Updating without losing progress

Android permits an in-place update only when the APK has the same application ID and signing certificate as the installed app. This CI fallback has a temporary debug key, so a new CI build may not update an older debug installation.

Before uninstalling or changing signing identities:

1. Open Climber AI and pause learning.
2. Tap **Exportar cerebro y experiencias**.
3. Save the JSON file somewhere safe.
4. Install the new APK.
5. Open Climber AI and use **Importar cerebro y experiencias**.

The backup includes weights, model statistics, and bounded experience history. Keep more than one copy of important backups. Version 0.3.0 retains the current schema 3 importer.

## First-run steps

1. Install the APK.
2. Enable the Climber AI accessibility service in Android Settings.
3. Start screen capture and approve Android's screen-sharing prompt.
4. Tap **Detectar Getting Over It** and switch directly to the game.
5. Confirm the detected package in the Climber AI notification.
6. Confirm the game in the notification. Learning starts automatically when you return to Getting Over It; the notification then lets you pause or send manual feedback.
7. Watch the in-app diagnostics for player/hammer/support estimates and for the last gesture result.

Use **+1 progreso** or **-1 caída** in the notification to provide manual feedback when the automatic estimate is wrong.

## Privacy and safety

Android requires explicit user approval for screen capture and explicit enablement of the accessibility service. Gesture injection is gated by the exact game package. The service suspends gestures when the game is no longer in the foreground. The app does not read text, contacts, messages, or other app content.
