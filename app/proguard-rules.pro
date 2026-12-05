# The Rust engine exposes a JNI bridge from package netmerge. Keep the
# bridge names stable because native code can reference generated members.
-keep class netmerge.** { *; }
