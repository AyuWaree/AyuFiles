-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod

# Keep our serializable models and Kotlinx Serialization metadata
-keep class com.ayuware.filemanager.model.** { *; }
-keepclassmembers class com.ayuware.filemanager.model.** {
    *** Companion;
    *;
}
-keepclasseswithmembers class * {
    @kotlinx.serialization.Serializable <methods>;
}
-if @kotlinx.serialization.Serializable class **
-keepclassmembers class <1> {
    static <1>$Companion Companion;
}

# Keep JSch ciphers/kex loaded dynamically via Class.forName
-keep class com.jcraft.jsch.** { *; }
-dontwarn com.jcraft.jsch.**
-dontwarn org.ietf.jgss.**
-dontwarn java.lang.management.**

# Keep Apache Commons Net FTP/FTPS
-keep class org.apache.commons.net.** { *; }
-dontwarn org.apache.commons.net.**

# Keep libsu
-keep class com.topjohnwu.superuser.** { *; }
-keepclassmembers class * extends com.topjohnwu.superuser.Shell$Initializer { *; }
