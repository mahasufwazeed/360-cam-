-keepclassmembers class * implements com.photo360.camera.stitching.NativeProgressCallback {
    public void onStageProgress(java.lang.String, int);
}
-keepclassmembers class com.photo360.camera.stitching.** {
    native <methods>;
}
