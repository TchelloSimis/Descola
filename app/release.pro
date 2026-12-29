# Preserve the editable album schema, release instrumentation API and JNI bindings.
-keepattributes Signature,*Annotation*,InnerClasses,EnclosingMethod
-keep class com.tchello.descola.** { *; }
-keep class ai.onnxruntime.** { *; }
-dontobfuscate

# The external instrumentation APK calls these entry points after shrinking.
# Keep only the clock constructor, generated Compose markers and yield bridge.
-keepclassmembers class androidx.compose.runtime.BroadcastFrameClock {
    <init>(kotlin.jvm.functions.Function0,int,kotlin.jvm.internal.DefaultConstructorMarker);
}
-keepclassmembers class androidx.compose.runtime.ComposerKt {
    public static void sourceInformationMarkerStart(androidx.compose.runtime.Composer,int,java.lang.String);
    public static void sourceInformationMarkerEnd(androidx.compose.runtime.Composer);
}
-keep class kotlinx.coroutines.YieldKt {
    public static java.lang.Object yield(kotlin.coroutines.Continuation);
}
