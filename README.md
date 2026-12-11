# NovaFlow
Android 13 compatible launcher prototype. Kotlin / Compose, JDK 17, Gradle 8.7, Android SDK 34.

Open this folder in Android Studio, sync Gradle, select a phone or emulator, and Run. Alternatively, with Gradle 8.7 installed, run `gradle assembleDebug`. APK output: app/build/outputs/apk/debug/app-debug.apk. No Gradle wrapper is bundled. Set NovaFlow as default using its Settings screen; revert via Android Settings > Apps > Default apps > Home app.

Tap an app to launch; hold to toggle favorite. Search and alphabet index navigate the list. Settings offers three translucent gradient themes and a lock-screen studio. The studio saves clock preview preferences and can apply a real lock-screen gradient wallpaper. It does not replace the Android keyguard or change the actual system clock. Glass uses translucent surfaces rather than live blur. No internet permission, overlays, accessibility service, or notification access. This is an uncompiled prototype, not a production-tested APK. Widgets, icon packs, and gesture customization are not implemented.

## Version 2.0
Animated in-app backdrop with Compose blur (Android 12+), adjustable glass tint, built-in clock/date/battery widgets, icon shapes and installed appfilter XML icon packs (unmapped icons fall back to system icons). Control Center supports persistent tile selection and ordering, system settings shortcuts, media volume and launcher-window brightness. It does not replace system Quick Settings or the secure lock screen. Blur is applied to the in-app backdrop, not arbitrary content behind each card. Third-party Android AppWidgets and non-XML icon packs are not supported. No root or accessibility service required. Build and device testing remain outstanding.

## v3 Advanced Permissions
Settings > Advanced Permissions Center provides live default-home and write-settings status, optional system brightness authorization, and an Android widget picker with one hosted widget. Adaptive brightness can override manual changes. Notification settings are a shortcut only; notification reading is not implemented. Widget picker availability varies by device. No root, accessibility service, or lock-screen bypass. Not compiled or device-tested.

## v4 Messaging Hub
Enable notification access from Advanced Permissions, then open Messages on the home screen. Only active message notification previews are shown, in memory; no history or cloud transfer. Direct replies require a free-form Android notification action explicitly marked as reply. Android grants broad notification access; revoke it at any time in system settings. Delivery is controlled by the original messaging app. No lock screen messaging. Source has not been compiled or device-tested.

## 4.1 Glass Messaging
Gradient translucent cards, nested message bubbles, glass reply fields and buttons inherit launcher opacity and the existing blurred animated backdrop. This is simulated frosted glass, not per-card backdrop sampling. Build and device testing pending.

## Version 5.0 performance
Auto selects Lite on Android low-RAM devices or memory class <=128 MB. Lite removes GPU backdrop blur and animation, retaining translucent glass. Full restores effects. Clock updates align to minutes in Lite and outside Home, and stop when activity pauses. App scanning and icon decoding run on a cancellable single worker; smaller icon bitmaps reduce memory. Search results are memoized. Compact list, favorites-only filter, clear search and system app management are available. No measured performance claims: build and device testing remain required.

## 5.1 Performance & Graphics
Auto, Performance, Balanced, Quality and Custom profiles. Battery saver override (checked on resume), custom motion and blur, opacity and reset. Existing Lite/Full settings migrate. No device benchmarks or build verification performed.

## 5.2 Fluid Motion
Optional scale/fade launch via ActivityOptions and launcher-only return animation. Performance mode disables custom motion; system animation settings are respected. Android/OEM may override cross-app transitions. No exact app-to-icon closing animation. Not compiled or device tested.

## 6.0 additions
Long press apps for favorites, hidden status, custom labels, individual icon shapes and folder membership. Folder tabs filter the home list. Launcher options restores hidden apps, configures title double-tap and downward swipe, toggles active notification counts, and exports/imports allowlisted preferences through Android's document picker. Search matches app labels and selected NovaFlow settings; Contacts opens the system contacts app (no direct contact indexing). Wallpaper studio applies gradients or selected photos separately to system home/lock wallpapers. Backup excludes widget bindings, notification contents and wallpaper images. Hidden apps are only a launcher display filter, not a security boundary. Individual icon customization is shape only, not arbitrary image replacement. Build/device testing pending.

## 7.0 incremental upgrade (not compiled)
Added bounded icon cache with trim callback, thermal fallback sampled on resume, manual safe graphics, reduced motion, optional haptics, wallpaper-derived palette, corner radius, message preview privacy, setup screen, animated alphabet taps and stricter backup key validation. Appearance switches apply via Apply appearance settings. Existing source retained. No Android SDK/Gradle build verified. Remaining requested work: drag/drop, full gestures, multi-widget resizing, shortcuts, contact search, custom icon images, work profiles, automatic themes, dedicated glass volume/folders, additional fonts, full island, refresh rate, automatic crash recovery, measured startup/battery optimization, app notification filters, translations, theme exchange and full accessibility audit. Offline core retained; not device tested.

## 7.1 incremental changes (not compiled)
Multiple external widgets in a horizontal row with height controls, in-launcher glass media volume dialog, glass folder selector, additional lock preview fonts, notification filtering in hub and badges, optional system theme palette and a renamed notification pill. Theme support and Nova Island are partial. Remaining: drag/drop, full gestures, shortcuts, contact search, custom icon images, work profiles, adaptive refresh, automatic crash recovery, startup/battery benchmarks, localization, theme-only transfer and accessibility audit. No APK or device verification.
