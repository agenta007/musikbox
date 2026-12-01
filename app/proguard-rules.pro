# kotlinx.serialization ships its own R8 rules; keep our DTO companions just in case.
-keepclassmembers @kotlinx.serialization.Serializable class app.musikbox.** {
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}
-dontwarn org.slf4j.**

# Vosk speech recognition talks to libvosk through JNA, which finds classes and methods by name.
-keep class com.sun.jna.** { *; }
-keep class * implements com.sun.jna.** { *; }
-keep class org.vosk.** { *; }
-dontwarn java.awt.**
