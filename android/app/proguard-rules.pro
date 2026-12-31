# OpenCV's native code looks these classes up by name.
-keep class org.opencv.core.** { *; }
-keepclasseswithmembers,includedescriptorclasses class org.opencv.** { native <methods>; }

# The same goes for ONNX Runtime, which listens for "Hey Milo".
-keep class ai.onnxruntime.** { *; }
