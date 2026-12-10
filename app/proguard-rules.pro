# FoodHub Release R8 / ProGuard Rules
# Keeps Gson DTOs, Retrofit/OkHttp contracts, Firebase, Cloudinary, and MapLibre safe under R8 shrinking.

# Preserve generics, annotations, and readable stack traces
-keepattributes Signature
-keepattributes *Annotation*
-keepattributes InnerClasses
-keepattributes EnclosingMethod
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# ---- App Data Models & DTOs (Gson / Firebase RTDB reflection) ----
-keep class com.example.dacs_3_composer.core.model.** { *; }
-keep class com.example.dacs_3_composer.data.remote.** { *; }
-keep class com.example.dacs_3_composer.data.repository.** { *; }

# Keep any DTO / API payload / status data class inside feature packages parsed by Gson
-keepclassmembers class com.example.dacs_3_composer.** {
    @com.google.gson.annotations.SerializedName <fields>;
}
-keep class com.example.dacs_3_composer.feature.**.*Dto { *; }
-keep class com.example.dacs_3_composer.feature.**.*Status { *; }
-keep class com.example.dacs_3_composer.feature.**.*Response { *; }
-keep class com.example.dacs_3_composer.feature.**.*Request { *; }
-keep class com.example.dacs_3_composer.feature.**.*Summary { *; }
-keep class com.example.dacs_3_composer.feature.**.*Item { *; }
-keep class com.example.dacs_3_composer.feature.**.*Draft { *; }

# ---- Gson ----
-keep class com.google.gson.reflect.TypeToken { *; }
-keep class * extends com.google.gson.reflect.TypeToken
-keep class * extends com.google.gson.TypeAdapter

# ---- Retrofit / OkHttp ----
-keepattributes RuntimeVisibleAnnotations, RuntimeVisibleParameterAnnotations
-keepclassmembers,allowshrinking,allowobfuscation interface * {
    @retrofit2.http.* <methods>;
}
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn retrofit2.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# ---- Firebase & Google Play Services ----
-keep class com.google.firebase.** { *; }
-dontwarn com.google.firebase.**

# ---- Cloudinary ----
-keep class com.cloudinary.** { *; }
-dontwarn com.cloudinary.**

# ---- MapLibre & OSMDroid ----
-keep class org.maplibre.** { *; }
-dontwarn org.maplibre.**
-keep class org.osmdroid.** { *; }
-dontwarn org.osmdroid.**
-dontwarn org.slf4j.**
-dontwarn javax.annotation.**
