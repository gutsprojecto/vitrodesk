# The engine's bindings are found by name through JNA.
-keep class com.sun.jna.** { *; }
-keep class uniffi.** { *; }
-dontwarn java.awt.**
# Called from C++.
-keep class de.feldlicht.vitrodesk.terminal.GhosttyVt { *; }
-keep class net.zetetic.database.** { *; }
