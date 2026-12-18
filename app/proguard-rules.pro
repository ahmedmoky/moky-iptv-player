# Keep line numbers for readable crash logs.
-keepattributes SourceFile,LineNumberTable
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

## NewPipeExtractor (YouTube trailer streams): Rhino runs YouTube's player JS, keep it whole.
-keep class org.mozilla.javascript.** { *; }
-keep class org.mozilla.classfile.ClassFileWriter
-dontwarn org.mozilla.javascript.tools.**
-keep class org.schabi.newpipe.extractor.timeago.patterns.** { *; }
-dontwarn javax.script.**
-dontwarn java.beans.**
-dontwarn jdk.dynalink.**
