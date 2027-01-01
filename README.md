# DailyMix — Health Connect + Galaxy Watch 9 Android Project

Complete Kotlin / Gradle Android project that wraps the **DailyMix** offline workout app with:
- **Two-way Samsung Health sync via Android Health Connect (`androidx.health.connect:connect-client:1.1.0`)**
  - Automatically writes finished bodyweight workouts (`ExerciseSessionRecord` + `TotalCaloriesBurnedRecord`).
  - Reads today's **Steps**, **Average Heart Rate (bpm)**, and **Active Calories** synced from your **Galaxy Watch 9** → Samsung Health → Health Connect.
- **Live Galaxy Watch 9 Workout Controls**
  - Tap **Watch** on *Today's Mix* to send a **Start** notification straight to your wrist.
  - During the workout, an ongoing notification mirrors the current exercise, countdown, and progress bar to your watch with **Pause / Resume**, **Next**, and **Stop** actions.
- **Offline Native Voice Coach (`TextToSpeech`) + Continuous 60 FPS Animated Male Figure**
- **Manual Time Input (`1–120 min`) & 5-Minute Interval Boxes (`5 min` → `60 min`)**

## Build the Health Connect APK

### Option 1 — Android Studio
1. Open `/home/antigravity/dailymix-gradle` in Android Studio.
2. Let Gradle sync (`androidx.health.connect:connect-client:1.1.0`).
3. Run **Build → Build Bundle(s) / APK(s) → Build APK(s)**.

### Option 2 — GitHub Actions (No Android Studio Needed)
1. Push this folder to a GitHub repository.
2. Open the **Actions** tab and download **`DailyMix-HealthConnect-APK`** from the finished workflow run.

## Enable Two-Way Sync on Your Phone (One-Time Setup)
1. Install the APK on your Android phone.
2. Open **Samsung Health → Settings → Health Connect** and allow **two-way sync** (Steps, Heart Rate, Exercise, Calories).
3. Open **DailyMix → Progress → Samsung Health · Health Connect → Connect** and grant permissions.
4. *(For Galaxy Watch 9 mirroring)*: Open **Galaxy Wearable → Watch settings → Notifications → App notifications** and ensure **DailyMix** is enabled.
