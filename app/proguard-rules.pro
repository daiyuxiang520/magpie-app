# magpie App 的 R8 规则。
#
# 项目里唯一依赖反射/序列化的地方是 kotlinx.serialization：
#   - Usage.kt / UsageIndex.kt / RequestStats.kt 用 @Serializable 解析 usage.jsonl；
#   - ConfigBackup.kt 用 org.json 手工读写（不走反射，无需规则）。
# 如果这里漏了规则，release 包会在「解析用量」时抛 SerializationException 而 debug 包正常，
# 是最典型的 R8 翻车点，所以显式保一层。

# 保留注解与泛型签名，序列化器靠这些元数据工作
-keepattributes *Annotation*, InnerClasses, Signature, RuntimeVisibleAnnotations, AnnotationDefault
-dontnote kotlinx.serialization.**

# kotlinx.serialization 官方规则（库自带 consumer rules 之外的兜底）
-if @kotlinx.serialization.Serializable class **
-keepclassmembers class <1> {
    static <1>$Companion Companion;
}
-if @kotlinx.serialization.Serializable class ** {
    static **$* *;
}
-keepclassmembers class <2>$<3> {
    kotlinx.serialization.KSerializer serializer(...);
}
-if @kotlinx.serialization.Serializable class ** {
    public static ** INSTANCE;
}
-keepclassmembers class <1> {
    public static <1> INSTANCE;
    kotlinx.serialization.KSerializer serializer(...);
}

# 本项目所有序列化器与 Companion 一律保留（类名混淆没关系，字段名由 @SerialName 固定）
-keep,includedescriptorclasses class com.usemagpie.app.**$$serializer { *; }
-keepclassmembers class com.usemagpie.app.** {
    *** Companion;
}
-keepclasseswithmembers class com.usemagpie.app.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# 崩溃栈保留行号，方便定位（体积代价很小）
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# 去掉 R8 对常见无害模式的提示噪音
-dontwarn org.jetbrains.annotations.**
