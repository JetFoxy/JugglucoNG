# xDrip-style persistent alarms — design

## Intent
An alert that has started must stay audible/tangible until a person presses Snooze or Stop. Today it silences itself after `alarmDurationSeconds` (default 5 s, max 60 s), a swipe dismisses it, and a tap on the notification acknowledges it.

## Goals
- Sound, vibration and flash continue until Snooze/Stop on the alarm screen, the notification, or the watch.
- Snooze = quiet for N minutes, then the alert fires again if the condition holds. Stop = quiet until the condition clears.
- The alert notification cannot be swiped away; tapping it opens the alarm screen with the two buttons.

## Non-goals
- Changing DND, quiet window, RestrictedMode (snooze-only) behaviour.
- Changing the watch flavour.
- Resuming sound after process death; looping a `Ringtone` fallback on API 26–27.
- Changing how alerts are evaluated or which thresholds fire.

## Approaches
- A. Continuous loop until acknowledged (chosen by the maintainer): no automatic stop on alert paths, looping sound, repeating vibration. Simplest model; matches xDrip+ default alerts.
- B. Timed burst + unlimited repeat: keeps silent gaps, needs a persisted retry session. Rejected: more machinery, still silent part of the time.
- C. Optional toggle: keeps the old auto-stop next to the new model. Rejected: two mental models and dead settings.

## Decisions
- Approach A for every standard and custom alert; the settings preview stays timed.
- Headset media buttons no longer stop a ringing alert (they would leave it silent with no acknowledgement).
- `alarmDurationSeconds` and retry controls are removed from the alert settings UI; stored values stay readable.
- Back does nothing on the alarm screen. Leaving it with Home re-posts the ongoing notification while the alert is unacknowledged and still ringing.
