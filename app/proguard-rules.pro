# Pertahankan simbol kelas bridge JNI agar nama fungsi Rust cocok saat R8/ProGuard aktif.
-keep class com.example.ultralightrecorder.jni.RustCoreBridge {
    *;
}
-keepclasseswithmembernames class * {
    native <methods>;
}
