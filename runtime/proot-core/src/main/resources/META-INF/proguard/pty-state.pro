# The bundled private Runtime's fd-relative cleanup entry is resolved by its JNI name.
-keepclasseswithmembers,allowoptimization class com.hilex.runtime.proot.core.PtyStateNative {
    native <methods>;
}
