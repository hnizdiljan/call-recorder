-keep class ai.onnxruntime.** { *; }

# LiteRT-LM JNI looks up Kotlin accessors by name, including SamplerConfig.getTopK().
-keep class com.google.ai.edge.litertlm.*Config { *; }
-keep class com.google.ai.edge.litertlm.LiteRtLmJni** { *; }
-keep class com.google.ai.edge.litertlm.InputData** { *; }
-keep class com.google.ai.edge.litertlm.Conversation$JniMessageCallbackImpl { *; }
