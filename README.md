# GlucoLock v2.0.0 for SIBIONICS (`com.sibionics.lockwidget`)

Native Android companion application that reads **live blood glucose readings** directly on-device from the official **SIBIONICS CGM** app (`com.sisensing.sijoy`, `com.sisensing.gs1eco.seas`, `com.sisensing.gs3`, `com.sisensing.companion.seas`, `com.sisensing.vsibionics`, `com.sisensing.eco`) — **even when SIBIONICS does not post a status-bar notification** — and displays them while your phone is **locked**.

## Why v2.0.0 Solves Missing SIBIONICS Notifications
Unlike Dexcom, the official Android **SIBIONICS GS1** app (`com.sisensing.sijoy`) does **not** display your continuous blood glucose number in Android's pull-down notification shade. GlucoLock v2.0.0 adds two direct on-device capture engines that need **no status-bar notification**:

1. **Engine A — 24/7 SIBIONICS Widget Host Bridge (`SibionicsWidgetHostBridge`)**
   - Hosts SIBIONICS's own Android `AppWidgetProvider` inside GlucoLock's 24/7 Foreground Service (`AppWidgetHost`).
   - Every 5 minutes—**even when your phone screen is off and locked**—when SIBIONICS updates its widget in the background, GlucoLock intercepts the incoming `RemoteViews` (`RemoteViewsExtractor`) and updates your Lock-Screen Card, Status-Bar Number Icon, Sparkline Widget, and High/Low Alerts.

2. **Engine B — Live SIBIONICS Screen & Home-Widget Reader (`SibionicsAccessibilityService`)**
   - Uses Android's `AccessibilityService` + [`SibionicsScreenTreeParser`](file:///home/antigravity/SibionicsLockWidget/app/src/main/java/com/sibionics/lockwidget/parser/SibionicsScreenTreeParser.kt) to read the large live glucose hero number directly from the SIBIONICS app UI (or from SIBIONICS's widget on your Home Screen launcher) while rejecting chart Y-axis numbers (`40`, `70`, `180`, `250`, `350`), target ranges (`70-180`), and Settings screens.
   - Works 100% offline with every SIBIONICS app version—even versions that include neither a notification nor an Android widget.

3. **Engine C — Deep Notification & Broadcast Reader (`SibionicsNotificationListenerService` & `ExternalGlucoseBroadcastReceiver`)**
   - Captures SIBIONICS alarm notifications, custom `RemoteViews` (`mActions` reflection + themed `FrameLayout` inflation), and local `glucodata.Minute` (Juggluco) / `BgEstimate` (xDrip+) broadcasts.

---

## Upgrading from v1.0.0 to v2.0.0

1. Install `GlucoLock-Sibionics-v2.0.0.apk` directly over v1.0.0 (Android updates it in-place and keeps your existing permissions).
2. Open **GlucoLock v2**:
   - **If Engine A says "SIBIONICS WIDGET FOUND":** Tap **Connect SIBIONICS Widget Bridge (24/7 While Locked)** and tap **Create / Allow**. It will now stream every 5 minutes in the background while locked!
   - **Enable Engine B (works on all SIBIONICS versions):**
     1. Tap **Enable Screen Reader** → **Installed apps** (or *Downloaded apps*) → **GlucoLock SIBIONICS Live Screen Reader** → toggle **ON**.
     2. *(Android 13/14/15 tip: If the toggle says "Restricted setting", tap **App Info (⋮)** inside GlucoLock → top-right **⋮** → **Allow restricted settings**, then turn **GlucoLock SIBIONICS Live Screen Reader** ON.)*
     3. Tap **Open SIBIONICS** inside GlucoLock — GlucoLock will immediately capture your live glucose reading and display it on your Lock Screen, status-bar number icon, and widget!
     4. *Tip if your SIBIONICS APK has no Android widget:* Leave the SIBIONICS screen open before pressing the Power button to lock your phone (or place SIBIONICS's widget on your Home Screen) so readings keep updating continuously.
