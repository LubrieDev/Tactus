# Only needed if isMinifyEnabled is turned on: JNA and UniFFI use reflection.
-keep class com.sun.jna.** { *; }
-keep class * implements com.sun.jna.** { *; }
-keep class dev.tactus.core.** { *; }
-dontwarn java.awt.**
