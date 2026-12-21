# UniFFI resolves native symbols through JNA reflection at runtime.
-keep class com.agustingigena.jumpvoice.core.** { *; }
-keep class com.sun.jna.** { *; }
-keep class * extends com.sun.jna.Structure { *; }
-keep class * implements com.sun.jna.Callback { *; }
-keepattributes *Annotation*

# JNA references desktop classes that are not part of Android.
-dontwarn java.awt.**
-dontwarn javax.swing.**
