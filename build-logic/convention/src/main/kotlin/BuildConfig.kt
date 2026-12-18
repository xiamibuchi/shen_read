/**
 * 全项目统一的 Android 编译参数。
 * 任何涉及 SDK / JVM / ABI 的变更只改这里，避免像旧项目那样分散在 3 个 build.gradle 里。
 */
object BuildConfig {
    const val COMPILE_SDK = 37

    /** 37.2 是当前最新的稳定 minor 平台版本。 */
    const val COMPILE_SDK_MINOR = 2
    const val TARGET_SDK = 36

    /** Android 12。旧项目 132 处 SDK_INT 判断里有 95 处（72%）在此之上可以直接删除。 */
    const val MIN_SDK = 31

    const val JVM_TARGET = "21"

    /**
     * 只保留 64 位 ARM 与 64 位 x86。
     * - arm64-v8a：覆盖全部现代真机
     * - x86_64：覆盖模拟器与极少数 Intel 设备
     * 32 位 armeabi-v7a / x86 已淘汰，不再打包。
     */
    val SUPPORTED_ABIS = listOf("arm64-v8a", "x86_64")

    const val NAMESPACE_PREFIX = "io.shenread"
}
