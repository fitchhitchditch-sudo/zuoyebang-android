-dontobfuscate
-keepattributes Signature,InnerClasses,EnclosingMethod
-dontwarn kotlin.**
-dontwarn kotlinx.**
-dontwarn javax.annotation.**
-dontwarn org.checkerframework.**
-dontwarn com.google.errorprone.**
-dontwarn android.support.**
-dontwarn androidx.**

-keep class com.lzu.cxhw.** { *; }
-keep class androidx.wear.tiles.** { *; }
-keep class androidx.wear.protolayout.** { *; }
-keep class androidx.wear.watchface.** { *; }
-keep class android.support.wearable.** { *; }
-keep class * extends androidx.wear.protolayout.protobuf.GeneratedMessageLite { *; }
-keep class * implements android.os.Parcelable {
    public static final android.os.Parcelable$Creator CREATOR;
}