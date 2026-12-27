# Preserve the editable album schema, release instrumentation API and JNI bindings.
-keepattributes Signature,*Annotation*,InnerClasses,EnclosingMethod
-keep class com.tchello.descola.** { *; }
-keep class ai.onnxruntime.** { *; }
-dontobfuscate
