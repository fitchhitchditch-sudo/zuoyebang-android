-dontobfuscate
-keepattributes Signature,InnerClasses,EnclosingMethod,RuntimeVisibleAnnotations,RuntimeVisibleParameterAnnotations,AnnotationDefault
-dontwarn kotlin.**
-dontwarn kotlinx.**
-dontwarn javax.annotation.**
-dontwarn org.checkerframework.**
-dontwarn com.google.errorprone.**
-dontwarn com.google.wear.**
-dontwarn androidx.wear.watchface.complications.data.ComplicationTextTemplate**

-keep class com.lzu.cxhw.** { *; }
-keep class androidx.wear.tiles.** { *; }
-keep class androidx.wear.protolayout.** { *; }
-keep class androidx.wear.watchface.** { *; }
-keep class android.support.wearable.** { *; }
-keep class com.google.common.util.concurrent.ListenableFuture { *; }
-keep class androidx.concurrent.futures.** { *; }
-keep class androidx.versionedparcelable.** { *; }
-keep public class androidx.**Parcelizer { *; }
-keep public class android.support.**Parcelizer { *; }
-keep class * extends androidx.wear.protolayout.protobuf.GeneratedMessageLite { *; }
-keep class * implements androidx.versionedparcelable.VersionedParcelable { *; }
-keep class * implements android.os.Parcelable {
    public static final ** CREATOR;
}
-keepnames class kotlinx.coroutines.internal.MainDispatcherFactory {}
-keepnames class kotlinx.coroutines.CoroutineExceptionHandler {}
-keep class kotlinx.coroutines.android.AndroidDispatcherFactory { *; }
-keep class kotlinx.coroutines.android.AndroidExceptionPreHandler { *; }
-keepclassmembers class kotlinx.coroutines.** { volatile <fields>; }
-keepclassmembers class kotlin.coroutines.SafeContinuation { volatile <fields>; }
-keep @androidx.annotation.Keep class * { *; }
-keepclasseswithmembers class * {
    @androidx.annotation.Keep <methods>;
    @androidx.annotation.Keep <fields>;
    @androidx.annotation.Keep <init>(...);
}
-keepclassmembers,allowobfuscation class * {
    @androidx.annotation.DoNotInline <methods>;
}