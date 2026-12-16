# ProGuard rules scoped exclusively to instrumented androidTest R8 builds (e.g. releaseLocalAndroidTest).
-dontwarn javax.lang.model.element.Modifier
-keep class com.example.*Test { *; }
-keep class com.example.MatgariEmulatorSmokeTest { *; }
