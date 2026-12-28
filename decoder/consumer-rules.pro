# Consumer ProGuard rules for the :decoder module.
#
# bpmf_jni.c 以 Java_<套件>_JniBpmfNative_*、Java_<套件>_JniTypoNative_* 名稱綁定，
# 類別名與 native 方法名都不能被混淆。
-keepclasseswithmembernames class com.bopomofobruce.decoder.JniBpmfNative {
    native <methods>;
}
-keepclasseswithmembernames class com.bopomofobruce.decoder.typo.JniTypoNative {
    native <methods>;
}
