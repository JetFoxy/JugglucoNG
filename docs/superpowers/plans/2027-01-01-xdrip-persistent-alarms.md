# xDrip-style persistent alarms Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A glucose/custom alert keeps ringing, vibrating and flashing until the user presses Snooze or Stop; nothing else acknowledges it.

**Architecture:** Approach A (continuous loop). The alert paths of `Notify.playringhier` no longer schedule an automatic stop, the sound loops, vibration repeats. The alert notification becomes ongoing with no swipe-dismiss and its tap opens the alarm screen. `AlarmActivity` ignores Back and, when it leaves without an acknowledgement, re-posts the notification. The settings preview keeps its timed stop.

**Tech Stack:** Java/Kotlin, Android `Notification.Builder`, `MediaPlayer`/`Ringtone`, JUnit 4 source-inspection tests (repo norm, see `Common/src/test/java/tk/glucodata/AlarmWindowFallbackTests.kt`).

**Spec:** `docs/superpowers/specs/2027-01-01-xdrip-persistent-alarms-design.md`

## Global Constraints

- Work only inside the worktree `.worktrees/xdrip-persistent-alarms` (branch `feat/xdrip-persistent-alarms`). Use absolute paths; do not `cd` around.
- Do NOT commit, push, or stash. Leave changes in the working tree.
- No code comments, no new dependencies, no new strings unless a task says so.
- Do not touch `Common/src/main/java/tk/glucodata/drivers/**`, `Common/src/main/cpp/**`, `Common/schemas/**`, any `*.so`, `local.properties`.
- Line numbers below are from this worktree and may shift by a few lines; anchor on the quoted code.
- Gradle is slow (cold 15–20 min). Run one task at a time with `--max-workers=1`, redirect output to a log file under `/private/var/folders/wh/0bz40mys3llb9f7smhc16xt00000gn/T/opencode/`, and use a 10-minute timeout with `background: true` if needed. Never run `testDebugUnitTest` (ambiguous); use `testMobileDebugUnitTest`.
- Android media-button stop, DND and quiet-window rules must keep their current behaviour except where a task changes them.
- Wear flavour: behaviour unchanged. Shared code must still compile for wear.

## Review Focus

1. Settings preview (`RingTones.java` → `Notify.playring(...)`) must still stop by itself. Test: Task 1 source test asserts the public `playring` passes `false`.
2. Snooze/Stop on the notification must still stop a looping alarm. Test: Task 1 source test asserts `AlertActions.handle` still calls `Notify.cancelRetrySession` before `Notify.stopalarm()` (unchanged).
3. Pressing Home while the alarm screen is up must leave a notification with Snooze/Stop. Test: Task 3 `AlarmUiLifecycleTests`.
6. Android 14+ lets a user swipe an ongoing notification away; swiping another JugglucoNG notification used to stop the alarm sound. Tests: Task 2 `alertNotificationIsOngoingAndRepostsOnSwipe`, `swipingAnotherNotificationDoesNotStopTheAlarm`.
4. Process death while ringing: the sound dies with the process and is not resumed. Known limitation, not fixed here; do not add code for it.
5. API 26–27 with a `Ringtone` fallback (MediaPlayer failed): the tone plays once, vibration and flash continue. Known limitation; do not add code for it.

---

### Task 1: Effects loop until acknowledged

**Files:**
- Create: `Common/src/main/java/tk/glucodata/alerts/AlertPersistencePolicy.kt`
- Create: `Common/src/test/java/tk/glucodata/alerts/AlertPersistencePolicyTests.kt`
- Create: `Common/src/test/java/tk/glucodata/PersistentAlarmSourceTests.kt`
- Modify: `Common/src/main/java/tk/glucodata/Notify.java`

**Interfaces:**
- Produces: `tk.glucodata.alerts.AlertPersistencePolicy` with
  `ringsUntilAcknowledged(persistent: Boolean): Boolean`,
  `vibrationRepeatIndex(persistent: Boolean): Int`,
  `schedulesAutomaticStop(persistent: Boolean): Boolean`,
  `allowsMediaButtonStop(persistent: Boolean): Boolean`.

- [ ] **Step 1: Write `AlertPersistencePolicyTests.kt`**

```kotlin
package tk.glucodata.alerts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AlertPersistencePolicyTests {
    @Test fun persistentAlarmRingsUntilAcknowledged() {
        assertTrue(AlertPersistencePolicy.ringsUntilAcknowledged(true))
        assertFalse(AlertPersistencePolicy.ringsUntilAcknowledged(false))
    }

    @Test fun persistentAlarmVibrationRepeatsFromTheStart() {
        assertEquals(0, AlertPersistencePolicy.vibrationRepeatIndex(true))
        assertEquals(-1, AlertPersistencePolicy.vibrationRepeatIndex(false))
    }

    @Test fun persistentAlarmHasNoAutomaticStop() {
        assertFalse(AlertPersistencePolicy.schedulesAutomaticStop(true))
        assertTrue(AlertPersistencePolicy.schedulesAutomaticStop(false))
    }

    @Test fun mediaButtonsCannotSilenceAPersistentAlarm() {
        assertFalse(AlertPersistencePolicy.allowsMediaButtonStop(true))
        assertTrue(AlertPersistencePolicy.allowsMediaButtonStop(false))
    }
}
```

- [ ] **Step 2: Write `PersistentAlarmSourceTests.kt`**

Reads `Common/src/main/java/tk/glucodata/Notify.java` as text (find the repo root like `AlarmWindowFallbackTests` does, with `File(root, "Common/src/main/java/tk/glucodata/Notify.java")`). Helpers: `block(signature: String): String` returning the method body from its signature to the matching closing brace (same algorithm as `AlarmWindowFallbackTests`), `body(name: String)` = `block(name)` with whitespace collapsed.

Tests (assert these exact substrings; whitespace between arguments must match, so keep each listed argument tail on one line):
- `alertPathIsPersistent`: `body("void mksound(int kind)")` contains `"kind, hapticProfileName, effectDurationMs, false, true);"`.
- `customAlertPathIsPersistent`: `body("private static void presentCustomAlert(")` contains `"hapticProfile, effectDurationMs, true, true);"`.
- `settingsPreviewStaysTimed`: `body("public static void playring(Ringtone ring, int duration")` contains `"onenot.playringhier(ring, duration, sound, flash, vibrate, disturb, kind);"` and `body("private synchronized void playringhier(Ringtone ring, int duration")` contains `"duration, sound, flash, vibrate, disturb, kind, null, -1L, false, false);"`.

The real overloads today (`Notify.java` ~2800–2815): a 7-arg `Ringtone` one delegating `..., kind, null, -1L)`; a 7-arg `AlertSoundHandle` one delegating the same; a 9-arg one with `hapticProfile, effectDurationMs` delegating `..., effectDurationMs, false)`; then the 10-arg method that does the work. All three delegating overloads end with `false, false)` after the change (customAlert=false, persistent=false).

- [ ] **Step 3: Run to verify red**

Run: `./gradlew :Common:testMobileDebugUnitTest --tests "tk.glucodata.alerts.AlertPersistencePolicyTests" --tests "tk.glucodata.PersistentAlarmSourceTests" --max-workers=1 > /private/var/folders/wh/0bz40mys3llb9f7smhc16xt00000gn/T/opencode/plan-t1-red.log 2>&1; tail -40 <that log>`
Expected: compilation failure (unresolved `AlertPersistencePolicy`).

- [ ] **Step 4: Create `AlertPersistencePolicy.kt`**

```kotlin
package tk.glucodata.alerts

object AlertPersistencePolicy {
    fun ringsUntilAcknowledged(persistent: Boolean): Boolean = persistent
    fun vibrationRepeatIndex(persistent: Boolean): Int = if (persistent) 0 else -1
    fun schedulesAutomaticStop(persistent: Boolean): Boolean = !persistent
    fun allowsMediaButtonStop(persistent: Boolean): Boolean = !persistent
}
```

- [ ] **Step 5: Make `Notify.java` persistent on the alert paths**

1. `AlertSoundHandle`: add field `private boolean looping;` and method `void setLooping(boolean value) { looping = value; }`. In `play()`, before `ringtone.play()` add `if (looping && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) ringtone.setLooping(true);`. Change `startMediaButtons()` to start only when `AlertPersistencePolicy.allowsMediaButtonStop(!looping)`.
2. In the 9-argument `playringhier(AlertSoundHandle soundHandle, int duration, boolean sound, boolean flash, boolean vibrate, boolean disturb, int kind, String hapticProfile, long effectDurationMs, boolean customAlert)`:
   - add a `final boolean persistent = customAlert || <a new last parameter boolean persistent>`; change the signature to take `boolean customAlert, boolean persistent` as its last two parameters.
   - every existing overload chain keeps its meaning: `playring(...)`, and the `(soundHandle, ..., effectDurationMs)` and `(..., effectDurationMs, hapticProfile-less)` overloads pass `persistent = false`.
   - `mksound(int kind)` calls `playringhier(soundHandle, duration, sound, flash, vibration, dist, kind, hapticProfileName, effectDurationMs, false, true);` on one line.
   - `presentCustomAlert` ends its call with `hapticProfile, effectDurationMs, true, true);` on one line.
   - before `canPlaySound` use: `soundHandle.setLooping(persistent)` (null-check).
   - vibration: replace `vibratealarm(kind, resolvedHapticProfile, duration, soundDelaySeconds)` with `vibratealarm(kind, resolvedHapticProfile, duration, soundDelaySeconds, tk.glucodata.alerts.AlertPersistencePolicy.INSTANCE.vibrationRepeatIndex(persistent))` and add that overload; the existing 4-arg overload delegates with `-1`. In `vibratealarm(..., int repeatIndex)` pass `repeatIndex` instead of `-1` to `vibrateWaveform(...)` and to the pre-26 `vibrator.vibrate(finitePattern.timings, repeatIndex)`.
   - automatic stop: wrap the block `final Runnable expectedStop = runstopalarm; stopschedule = Applic.scheduler.schedule(...)` in `if (tk.glucodata.alerts.AlertPersistencePolicy.INSTANCE.schedulesAutomaticStop(persistent)) { ... }` and add `else { stopschedule = null; }`.
   - the delayed-restart lambda inside (the `delayedAlertEffectSchedule` re-entry `target.playringhier(soundHandle, finalDuration, ...)`) must pass the same `customAlert, persistent` arguments it received.
   - also record `lastDeliveredAlert` nowhere yet (Task 3).
   - Update the stale comment in `setring` ("NOTE: Do NOT set looping here ...") by deleting it.
   - `AlertVibrationPattern.buildFinite` comment "Never hand Android an infinite alert vibration" stays; the method is unchanged.

- [ ] **Step 6: Run to verify green**

Run the Step 3 command again. Expected: `AlertPersistencePolicyTests` 4 passed, `PersistentAlarmSourceTests` 3 passed.

- [ ] **Step 7: Compile wear**

Run: `./gradlew :Common:compileWearDebugKotlin :Common:compileWearDebugJavaWithJavac --max-workers=1 > .../plan-t1-wear.log 2>&1; tail -30 <log>`
Expected: `BUILD SUCCESSFUL`.

---

### Task 2: Notification cannot be swiped or tapped away; it is re-posted while unacknowledged

**Files:**
- Modify: `Common/src/main/java/tk/glucodata/Notify.java`
- Modify: `Common/src/main/java/tk/glucodata/MainActivity.java`
- Modify: `Common/src/main/java/tk/glucodata/DeleteReceiver.java`
- Modify: `Common/src/main/java/tk/glucodata/receivers/AlarmActionReceiver.kt`
- Test: `Common/src/test/java/tk/glucodata/PersistentAlarmSourceTests.kt`

**Interfaces:**
- Consumes: Task 1 state.
- Produces:
  - `Notify.recordDeliveredAlert(int kind, float glvalue, String message, notGlucose glucose, String type, String deliveryMode, String customAlertId)`
  - `Notify.restoreAlarmNotificationIfUnacknowledged()`
  - `AlarmActionReceiver.ACTION_REPOST = "tk.glucodata.ACTION_REPOST"`

- [ ] **Step 1: Add failing tests** to `PersistentAlarmSourceTests.kt` (same `body(...)` helper; add a `text(path)` helper returning a whole file as text; root = worktree root found like `AlarmWindowFallbackTests` does):
- `alertNotificationIsOngoingAndRepostsOnSwipe`: `body("int alertTypeId, String deliveryModeOverride, String customAlertId)")` contains `.setOngoing(true)`, contains `setDeleteIntent(`, contains `AlarmActionReceiver.ACTION_REPOST`, contains `swipeDismissIntent.setAction(tk.glucodata.receivers.AlarmActionReceiver.ACTION_REPOST);`, and does not contain `loadNotificationDismissAction`, `AlertNotificationDismissAction` or `deleteAction`. The notification's own Snooze/Stop button intents (`ACTION_SNOOZE`, `ACTION_DISMISS`) stay and are not banned.
- `alertNotificationTapOpensTheAlarmScreen`: the same body contains `intent = mkAlarmPendingIntent(alarmGlucoseValue, message, glucose.rate, alertTypeId, customAlertId, currentDeliveryMode);` and does not contain `shouldAttemptAlarmWindow(currentDeliveryMode)`.
- `notificationTapDoesNotAcknowledge`: `text("Common/src/main/java/tk/glucodata/MainActivity.java")` does not contain `acknowledgeCurrentAlert`.
- `swipingAnotherNotificationDoesNotStopTheAlarm`: `text("Common/src/main/java/tk/glucodata/DeleteReceiver.java")` does not contain `Notify.stopalarm()`.
- `everyDeliveryIsRecorded`: the Notify text contains `"recordDeliveredAlert("` at least 4 times.
- `restoreOnlyRunsWhileTheAlertIsUnacknowledged`: `body("public static void restoreAlarmNotificationIfUnacknowledged()")` contains `presentedStandardAlertKind`, `presentedCustomAlert`, `isManualTestActive`, `isSnoozed` and `getisalarm`.

- [ ] **Step 2: Run to verify red**

`./gradlew :Common:testMobileDebugUnitTest --tests "tk.glucodata.PersistentAlarmSourceTests" --max-workers=1 > .../plan-t2-red.log 2>&1; tail -40 <log>`
Expected: exactly the 6 new tests fail.

- [ ] **Step 3: `Notify.java` — delivered-alert record and restore**

- Add `private static DeliveredAlert lastDeliveredAlert;` and `private static final class DeliveredAlert` with final fields `int kind; float glvalue; String message; notGlucose glucose; String type; String deliveryMode; String customAlertId;` and one constructor.
- `public static void recordDeliveredAlert(int kind, float glvalue, String message, notGlucose glucose, String type, String deliveryMode, String customAlertId)` stores a new `DeliveredAlert` with `copyGlucoseSnapshot(glucose, glvalue)`.
- Call it in three places, nothing else: at the top of `deliverTriggeredAlert(int kind, float glvalue, String message, notGlucose strglucose, String type)` with `(kind, glvalue, message, strglucose, type, getDeliveryMode(kind), null)`; in `lossofsignalalarm(...)` inside its `if (alarm) {` right after `supersedeAlarmWindowFallback();` with `(kind, Float.NaN, message, new notGlucose(System.currentTimeMillis(), "", Float.NaN, 0), alertChannelForKind(kind), getDeliveryMode(kind), null)`; in `presentCustomAlert(...)` right after the line `String mode = normalizeDeliveryMode(deliveryMode);` (the earliest point where `message`, `typeStr`, `glucoseStr` and `mode` all exist) with `(kind, glucoseValue, message, glucoseStr, typeStr, normalizeDeliveryMode(mode), customAlertId)`.
- `public static void restoreAlarmNotificationIfUnacknowledged()` with exactly this logic:
  ```java
  final DeliveredAlert delivered = lastDeliveredAlert;
  if (delivered == null || onenot == null || isWearable) return;
  final boolean live = delivered.customAlertId != null ? presentedCustomAlert
          : presentedStandardAlertKind == delivered.kind;
  if (!live) return;
  final AlertType alertType = AlertType.Companion.fromId(delivered.kind);
  if (alertType != null && (AlertStateTracker.INSTANCE.isManualTestActive(alertType)
          || SnoozeManager.INSTANCE.isSnoozed(alertType))) return;
  if (!getisalarm()) return;
  onenot.makeseparatenotification(delivered.glvalue, delivered.message, delivered.glucose, delivered.type,
          delivered.kind, delivered.deliveryMode, delivered.customAlertId);
  ```

- [ ] **Step 4: `Notify.makeseparatenotification` — ongoing, repost, tap**

- Replace the `if (AlertDeliveryPolicy.shouldAttemptAlarmWindow(currentDeliveryMode)) { ... } else { intent = mkpending(customAlertId); }` block with: try `intent = mkAlarmPendingIntent(alarmGlucoseValue, message, glucose.rate, alertTypeId, customAlertId, currentDeliveryMode);` for every mode, `catch (Throwable e)` → keep the existing log line and `intent = mkpending(customAlertId);`.
- Delete the whole `swipeDismissIntent` construction with its comment and the `AlertRepository.INSTANCE.loadNotificationDismissAction()` read. Build instead:
  ```java
  Intent swipeDismissIntent = new Intent(Applic.app, tk.glucodata.receivers.AlarmActionReceiver.class);
  swipeDismissIntent.setAction(tk.glucodata.receivers.AlarmActionReceiver.ACTION_REPOST);
  ```
  and keep the existing line `GluNotBuilder.setDeleteIntent(swipeDismissPendingIntent);` using it.
- After `GluNotBuilder.setPriority(Notification.PRIORITY_HIGH);` add `GluNotBuilder.setOngoing(true);` and `GluNotBuilder.setAutoCancel(false);`.
- Add to `AlarmActionReceiver` companion: `const val ACTION_REPOST = "tk.glucodata.ACTION_REPOST"`, and a branch `ACTION_REPOST -> Notify.restoreAlarmNotificationIfUnacknowledged()`.

- [ ] **Step 5: `MainActivity.handleIntent`** — delete the `if (extras.getBoolean(Notify.fromnotification, false)) { ... return; }` branch; delete `Notify.acknowledgeCurrentAlert()` (both overloads) after grepping `acknowledgeCurrentAlert` in `Common/src` finds no other user.

- [ ] **Step 6: `DeleteReceiver.onReceive`** — delete the `if (action != null && action.equals(clearnotification)) { ... Notify.stopalarm(); } else { ... }` block so the receiver only calls `Notify.forgetPublishedOngoingContent();`. Leave `getDeleteIntent()` and `clearnotification` as they are.

- [ ] **Step 7: Run to verify green** (Step 2 command). Expected: all `PersistentAlarmSourceTests` pass.

- [ ] **Step 8: Run neighbours**

`./gradlew :Common:testMobileDebugUnitTest --tests "tk.glucodata.AlarmWindowFallbackTests" --tests "tk.glucodata.WearAlertSyncTests" --tests "tk.glucodata.arch.ArchitectureGateTests" --tests "tk.glucodata.alerts.*" --max-workers=1 > .../plan-t2-neigh.log 2>&1; tail -30 <log>`
Expected: all pass. If `AlarmWindowFallbackTests` needs new stubs in its hand-written harness, add them there.

---

### Task 3: Alarm screen cannot be left silently

**Files:**
- Modify: `Common/src/main/java/tk/glucodata/Notify.java`
- Modify: `Common/src/mobile/java/tk/glucodata/ui/AlarmActivity.kt`
- Create: `Common/src/test/java/tk/glucodata/AlarmUiLifecycleTests.kt`

**Interfaces:**
- Consumes: `Notify.restoreAlarmNotificationIfUnacknowledged()` from Task 2.

- [ ] **Step 1: Write `AlarmUiLifecycleTests.kt`** (same text helpers; reads `Notify.java` and `Common/src/mobile/java/tk/glucodata/ui/AlarmActivity.kt`):
- `leavingTheAlarmScreenRestoresTheNotification`: `block("public static void setAlarmUiVisible(boolean visible)")` contains `restoreAlarmNotificationIfUnacknowledged()`.
- `backCannotCloseTheAlarmScreen`: the `AlarmActivity.kt` text contains `onBackPressedDispatcher.addCallback(this) { }`.

- [ ] **Step 2: Run to verify red**

`./gradlew :Common:testMobileDebugUnitTest --tests "tk.glucodata.AlarmUiLifecycleTests" --max-workers=1 > .../plan-t3-red.log 2>&1; tail -40 <log>`
Expected: 2 failures.

- [ ] **Step 3: Implement**

- `Notify.setAlarmUiVisible(boolean visible)`: after `alarmUiVisible = visible;` add `if (!visible) restoreAlarmNotificationIfUnacknowledged();`.
- `AlarmActivity.onCreate`: right after `super.onCreate(savedInstanceState)` add `onBackPressedDispatcher.addCallback(this) { }` and `import androidx.activity.addCallback`.

- [ ] **Step 4: Run to verify green** (Step 2 command). Expected: 2 passed.

- [ ] **Step 5: Compile wear and run neighbours**

`./gradlew :Common:compileWearDebugKotlin :Common:compileWearDebugJavaWithJavac --max-workers=1 > .../plan-t3-wear.log 2>&1; tail -30 <log>` → `BUILD SUCCESSFUL`.
`./gradlew :Common:testMobileDebugUnitTest --tests "tk.glucodata.Alarm*" --tests "tk.glucodata.ui.*" --tests "tk.glucodata.receivers.*" --max-workers=1 > .../plan-t3-neigh.log 2>&1; tail -40 <log>` → all pass; a test that asserts the removed swipe-ack or `fromnotification` behaviour gets its assertion updated to the new behaviour and is named in the report.

---

### Task 4: Settings no longer offer an automatic stop

**Files:**
- Modify: `Common/src/mobile/java/tk/glucodata/ui/alerts/CommonAlertSettings.kt`
- Test: `Common/src/testMobile/java/tk/glucodata/ui/alerts/GlobalAlertSettingsCardTests.kt` (only if it breaks)

- [ ] **Step 1:** In `CommonAlertSettings.kt` delete the `// === Duration ===` `AnimatedVisibility { DurationSlider(...) }` block and the `// === Retry === RetrySettings(...)` call. Leave `RetrySettings`, `DurationSlider`, `AlertConfig` fields and `AlertRepository` untouched.
- [ ] **Step 2:** Run `./gradlew :Common:testMobileDebugUnitTest --tests "tk.glucodata.ui.alerts.*" --max-workers=1 > .../plan-t4.log 2>&1; tail -40 <log>`; fix only assertions that referenced the two removed controls; report each.
- [ ] **Step 3:** Final check: `./gradlew :Common:assembleMobileDebug -PjugglucoAbi=arm64-v8a --max-workers=1 > .../plan-final.log 2>&1; tail -20 <log>` → `BUILD SUCCESSFUL`.

## Self-review

Spec coverage: loop until button (T1), no swipe/tap ack (T2), screen cannot be left silently (T3), dead settings removed (T4). Custom alerts share T1–T3 paths. Watch unchanged (repost is phone-only; wear `AlarmActivity` untouched). Known gaps: process death, API 26–27 ringtone fallback.
