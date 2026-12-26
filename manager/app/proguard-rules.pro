# The Rust engine exposes a JNI bridge from package netmerge. Keep the
# bridge names stable because native code can reference generated members.
-keep class netmerge.** { *; }

# Rust calls this method by name to find the app behind a flow. R8 must not
# rename it on the implementing class, which lives outside netmerge.
-keepclassmembers class * implements netmerge.OwnerResolver { *; }
