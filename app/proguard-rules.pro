# Keep libsu shell & RootService IPC classes
-keep class com.topjohnwu.superuser.** { *; }
-keep class com.adbguard.app.root.AdbGuardRootService { *; }
-keep class com.adbguard.app.root.IAdbGuardRoot** { *; }
-keep class com.adbguard.app.root.IAdbGuardCallback** { *; }
