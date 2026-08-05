# SEC release ProGuard / R8

-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod,SourceFile,LineNumberTable
-keepattributes RuntimeVisibleAnnotations,RuntimeInvisibleAnnotations

# Line numbers stay usable via the mapping file, but the original file names are
# replaced so the APK does not hand out the source layout.
-renamesourcefileattribute SEC

# App models used by Gson. Only the field names need to survive. Gson maps JSON
# keys to fields, so the classes themselves can still be renamed. Keeping the
# whole class (methods included) would needlessly expose the data model.
-keepclassmembers class com.sec.vault.data.LocalStore$** {
    <fields>;
}

# Native secp256k1
-keep class fr.acinq.secp256k1.** { *; }
-keepclassmembers class fr.acinq.secp256k1.** { *; }
-dontwarn fr.acinq.secp256k1.**

# BouncyCastle
-keep class org.bouncycastle.** { *; }
-dontwarn org.bouncycastle.**

# OkHttp / Okio
-dontwarn okhttp3.**
-dontwarn okio.**
-keep class okhttp3.internal.publicsuffix.PublicSuffixDatabase { *; }

# Gson
-keepclassmembers,allowobfuscation class * {
  @com.google.gson.annotations.SerializedName <fields>;
}
-keep,allowobfuscation,allowshrinking class com.google.gson.reflect.TypeToken
-keep,allowobfuscation,allowshrinking class * extends com.google.gson.reflect.TypeToken

# ZXing
-keep class com.google.zxing.** { *; }
-keep class com.journeyapps.barcodescanner.** { *; }

# AndroidX security / biometric
-keep class androidx.security.crypto.** { *; }
-dontwarn androidx.security.crypto.**

# Keep native methods
-keepclasseswithmembernames class * {
    native <methods>;
}

# Embedded Tor
-keep class org.torproject.** { *; }
-keep class net.freehaven.tor.** { *; }
-dontwarn org.torproject.**
-dontwarn net.freehaven.tor.**
-dontwarn androidx.localbroadcastmanager.**
