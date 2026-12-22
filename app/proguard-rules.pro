# Pomocníka přímého záznamu spouští příkaz app_process podle jména třídy, z kódu aplikace ho nevolá nic.
-keep class cz.hnizdil.callrecorder.direct.DirectHelper {
    public static void main(java.lang.String[]);
}

# ONNX Runtime volá své třídy z nativního kódu přes JNI.
-keep class ai.onnxruntime.** { *; }

# LiteRT-LM hledá z nativního kódu třídy a přístupové metody podle jména.
-keep class com.google.ai.edge.litertlm.*Config { *; }
-keep class com.google.ai.edge.litertlm.LiteRtLmJni** { *; }
-keep class com.google.ai.edge.litertlm.InputData** { *; }
-keep class com.google.ai.edge.litertlm.Conversation$JniMessageCallbackImpl { *; }
