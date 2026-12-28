# LifeApp ProGuard / R8 rules
# Applied when isMinifyEnabled = true in release builds.

# Gson generic type info and annotations
-keepattributes Signature
-keepattributes *Annotation*
-keepattributes EnclosingMethod
-keepattributes InnerClasses

-keep class sun.misc.Unsafe { *; }
-keep class com.google.gson.stream.** { *; }
-keep class com.google.gson.reflect.TypeToken { *; }
-keep class * extends com.google.gson.reflect.TypeToken

# Preserve classes and fields annotated for Gson serialization
-keepclassmembers,allowobfuscation class * {
    @com.google.gson.annotations.SerializedName <fields>;
}

# Preserve config, cache, and feature data models deserialized via Gson
-keep class com.example.lifeapp.config.model.** { *; }
-keep class com.example.lifeapp.config.repository.AppConfigRepository$Raw* { *; }
-keep class com.example.lifeapp.feature.**.data.model.** { *; }
-keep class com.example.lifeapp.feature.**.data.remote.** { *; }

# Retrofit interfaces and annotations
-keep,allowobfuscation,allowshrinking interface retrofit2.Call
-keep,allowobfuscation,allowshrinking class retrofit2.Response
-keep,allowobfuscation,allowshrinking class kotlin.coroutines.Continuation
-keepattributes RuntimeVisibleAnnotations, RuntimeVisibleParameterAnnotations

-if interface * { @retrofit2.http.* <methods>; }
-keep,allowobfuscation interface <1>

# Room database & entities
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class * { *; }
