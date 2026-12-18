# The separate Hilt instrumentation graph links these contracts and generated factories at runtime.
# Keep the injection seam only in the opt-in probe; engine classes retain production R8 optimization.
-keep class dagger.** { *; }
-keep @dagger.hilt.EntryPoint interface * { *; }
-keep @dagger.hilt.internal.GeneratedEntryPoint interface * { *; }
# A separately compiled test invokes this app boundary; its implementation remains optimized.
-keep interface io.shenread.core.contracts.source.SourceParser { *; }
-keep class * implements dagger.internal.Factory { *; }
# AndroidJUnitRunner invokes Trace even when the production app's tracing calls were optimized away.
-keep class androidx.tracing.** { *; }
# Instrumentation shares the target APK's Kotlin runtime, including facades unused by production.
-keep class kotlin.** { *; }
-keep class kotlinx.coroutines.** { *; }
