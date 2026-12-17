# Beeper: FFmpegKitWorker's native library finds the class and these methods by name
-keep class com.arthenica.ffmpegkit.FFmpegKitWorker {
    static int openFile(byte[], int);
    static int checkFile(byte[], int);
    static int safOpen(int);
    static int safClose(int);
    native <methods>;
}

# Beeper: FFmpegKitWorkers reads FFmpegKitConfig's SAF url registry through reflection
-keepclassmembers class com.arthenica.ffmpegkit.FFmpegKitConfig {
    private static android.util.SparseArray safIdMap;
}
