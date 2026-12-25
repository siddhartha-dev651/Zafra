# RNNoise: C symbol class aur method ke naam se match hote hain
-keep class com.family.zafra.RNNoise { *; }
-keepclasseswithmembernames,includedescriptorclasses class * { native <methods>; }
# sherpa-onnx: native code config fields naam se padhta hai aur result classes banata hai
-keep class com.k2fsa.sherpa.onnx.** { *; }
# Media3 aur ML Kit ke AAR apne consumer rules khud laate hain (ML Kit abhi dependency nahi hai)
# Crash report mein line numbers
-keepattributes SourceFile,LineNumberTable
