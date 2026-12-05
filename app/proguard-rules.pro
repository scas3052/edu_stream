# kotlinx.serialization (ApiConfig is stored as JSON)
-keepclassmembers class org.edustream.app.** {
    *** Companion;
}
-keepclasseswithmembers class org.edustream.app.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class org.edustream.app.**$$serializer { *; }
