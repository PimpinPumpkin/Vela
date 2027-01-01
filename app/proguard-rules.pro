# R8/ProGuard rules for the Vela app.
#
# MapLibre, Compose, Hilt and Coil all ship their own consumer rules. :core
# contributes the kotlinx.serialization keeps. The only thing we add here is a
# belt-and-suspenders keep on our model package, whose enum names show up in
# persisted nav state.
-keepnames class app.vela.core.model.** { *; }

# sherpa-onnx neural-TTS runtime (vendored AAR). Its JNI resolves the Kotlin config classes AND
# their fields by their ORIGINAL fully-qualified names (FindClass / GetFieldID) at OfflineTts init.
# R8 renaming/stripping them makes the native side throw ClassNotFoundError and SIGABRT the process
# — the AAR ships no consumer rules, so we keep the whole package (classes + members) un-renamed.
-keep class com.k2fsa.sherpa.onnx.** { *; }
-dontwarn com.k2fsa.sherpa.onnx.**

# Cronet from 159 refers to a platform class newer than compileSdk 37, which it only uses on a
# device that has it. scripts/build-cronet-aar.sh puts the same rule in AARs it packs; the ones
# already on the cronet-runtime release lack it.
-dontwarn android.net.http.FinishedRequestTimings

# kotlinx.serialization (also in :core consumer rules; harmless to repeat).
-keepclasseswithmembers class **$$serializer { *; }
-keepclassmembers class **.Companion {
    kotlinx.serialization.KSerializer serializer(...);
}
-if @kotlinx.serialization.Serializable class **
-keepclassmembers class <1> {
    static <1>$Companion Companion;
}

# The optimized map startup cast Composer.Empty to Function2 in the puck effect.
# Preserve sentinel identity and the cache check in this unusually large composable.
-keep,allowobfuscation class androidx.compose.runtime.Composer$Companion$Empty$1 { *; }
-keepclassmembers,allowobfuscation class app.vela.ui.map.VelaMapViewKt {
    static *** VelaMapView(...);
}
