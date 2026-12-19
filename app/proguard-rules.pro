# 有声小筑暂不开启混淆/压缩（家庭自用，优先可诊断性）。
# 若未来开启，sherpa-onnx 的 JNI 类需要保留：
-keep class com.k2fsa.sherpa.onnx.** { *; }
