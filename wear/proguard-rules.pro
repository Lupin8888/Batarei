# Сервисы, плитка, комплекции и приёмники объявлены в манифесте — их R8 сохраняет сам.
-keep class com.example.gauges.** extends android.app.Service { *; }
-keep class com.example.gauges.** extends android.content.BroadcastReceiver { *; }
-dontwarn org.slf4j.**
-dontwarn com.google.errorprone.annotations.**
-dontwarn javax.annotation.**
-dontwarn org.checkerframework.**
-dontwarn com.google.j2objc.annotations.**
