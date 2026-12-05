# Rules (de)serialised with kotlinx.serialization
-keepclassmembers class org.edustream.adguard.** {
    *** Companion;
}
-keepclasseswithmembers class org.edustream.adguard.** {
    kotlinx.serialization.KSerializer serializer(...);
}
