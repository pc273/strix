# Release only: benchmark timing marks compile to nothing.
-assumenosideeffects class dev.strix.core.common.perf.PerfMarks {
    public static void mark(...);
}
-assumevalues class dev.strix.core.common.perf.PerfMarks {
    public static dev.strix.core.common.perf.PerfMarks$Sink sink return null;
}
