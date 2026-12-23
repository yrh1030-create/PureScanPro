# ---------- OpenCV ----------
-keep class org.opencv.** { *; }

# ---------- ML Kit / GMS ----------
-keep class com.google.mlkit.** { *; }
-keep class com.google.android.gms.internal.mlkit_** { *; }
-dontwarn com.google.mlkit.**

# ---------- Room ----------
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class *
-keep class com.purescan.pro.data.** { *; }

# ---------- 预留的端侧 AI 模型接口（LiteRT / ONNX 实现类可能通过反射加载） ----------
-keep class * implements com.purescan.pro.utils.AiEnhanceUtils$EnhanceModel { *; }
-keep class * implements com.purescan.pro.utils.HandwritingRemovalUtils$SegmentationModel { *; }

-dontwarn org.xmlpull.v1.**
-dontwarn javax.annotation.**

# ---------- ONNX Runtime（本地代码按类名查找 Java 类） ----------
-keep class ai.onnxruntime.** { *; }
