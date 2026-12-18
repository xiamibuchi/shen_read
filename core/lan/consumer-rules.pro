# Protobuf Lite 的消息描述按字段名反射访问生成字段。
-keepclassmembers class io.shenread.protocol.lan.v1.** extends com.google.protobuf.GeneratedMessageLite {
    <fields>;
}

# Gson records form the persisted identity and the v1 wire contract, including private request types.
-keep class io.shenread.core.lan.LanIdentity { *; }
-keep class io.shenread.core.lan.LanBrowserGrant { *; }
-keep class io.shenread.core.lan.LanHttpServer$RestoreRequest { *; }
-keep class io.shenread.core.lan.LanHttpServer$ConfirmAll { *; }
-keep class io.shenread.core.lan.LanPeer { *; }
-keep class io.shenread.core.lan.LanPairingRequest { *; }
-keep class io.shenread.core.lan.LanPairingTicket { *; }
-keep class io.shenread.core.lan.LanPairingResult { *; }
-keep class io.shenread.core.lan.LanHttpServer$PairRequest { *; }
-keep class io.shenread.core.lan.LanHttpServer$HandoffRequest { *; }
-keep class io.shenread.core.lan.LanHttpServer$DeviceId { *; }
-keep class io.shenread.core.lan.LanHttpServer$DeviceName { *; }
-keep class io.shenread.core.lan.LanDeviceView { *; }
-keep class io.shenread.core.lan.LanRemotePeer { *; }
-keep class io.shenread.core.lan.LanReciprocalGrant { *; }
-keep class io.shenread.core.lan.LanRemoteDeviceView { *; }
-keep class io.shenread.core.lan.LanTransfer* { *; }
-keep class io.shenread.core.lan.ReceiveManifest { *; }
-keep class io.shenread.core.lan.Name { *; }
-keep class io.shenread.core.lan.Books { *; }
-keep class io.shenread.core.lan.SourceUrls { *; }
-keep class io.shenread.core.lan.SourceJson { *; }
-keep class io.shenread.core.lan.SourceCommit { *; }
-keep class io.shenread.core.lan.TaskId { *; }
-keep class io.shenread.core.lan.CheckRequest { *; }
-keep class io.shenread.core.lan.DebugRequest { *; }
-keep class io.shenread.core.lan.CatalogStart { *; }
-keep class io.shenread.core.lan.CatalogTaskId { *; }
-keep class io.shenread.core.contracts.repository.Lan* { *; }
-keep class io.shenread.core.contracts.repository.WebBook { *; }
-keep class io.shenread.core.contracts.repository.WebChapter { *; }
-keep class io.shenread.core.contracts.repository.WebProgressUpdate { *; }
-keep class io.shenread.core.contracts.repository.WebProgressChoice { *; }
-keep class io.shenread.core.contracts.repository.WebProgressState { *; }
-keep class io.shenread.core.lan.OpenProgressRequest { *; }

-keep class io.shenread.core.lan.ProgressExchangeRequest { *; }
-keep class io.shenread.core.lan.ProgressExchangeRequest { *; }
-keep class io.shenread.core.contracts.repository.LanProgressBook { *; }
-keep class io.shenread.core.contracts.repository.LanProgressLink { *; }
-keep class io.shenread.core.contracts.repository.LanProgressSnapshot { *; }
-keep class io.shenread.core.contracts.repository.WebHandoff { *; }
-keep class io.shenread.core.contracts.repository.WebTextSpan { *; }
-keep class io.shenread.core.contracts.repository.WebTocEntry { *; }
-keep class io.shenread.core.contracts.repository.WebProgress* { *; }
-keep class io.shenread.core.lan.OpenProgressRequest { *; }

# Ktor 的可选 JVM 调试器探测引用桌面管理 API，Android 不提供这些类。
-dontwarn java.lang.management.ManagementFactory
-dontwarn java.lang.management.RuntimeMXBean
