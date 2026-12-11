# Firebase Realtime Database читает простые типы — модели не нужны.
-dontwarn org.slf4j.**

# Виджеты: имена и классы не трогать (не склеивать, не переименовывать).
# Система и Glance запоминают виджеты по именам классов; если имя меняется между версиями,
# виджеты на экране теряют привязку и путаются.
-keep class * extends androidx.glance.appwidget.GlanceAppWidget { *; }
-keep class * extends androidx.glance.appwidget.GlanceAppWidgetReceiver { *; }
-keep class com.example.gauges.** extends android.content.BroadcastReceiver { *; }
-keep class com.example.gauges.** extends android.app.Service { *; }

# Вход через Google (Credential Manager): провайдер Play Services ищется по имени класса.
-if class androidx.credentials.CredentialManager
-keep class androidx.credentials.playservices.** { *; }
