package io.shenread.feature.replace

import io.shenread.core.model.settings.ReplaceRule
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 替换规则预览。
 *
 * 为什么需要：正则写错（尤其是灾难性回溯 `(a+)+b`）会让替换卡住整本书的正文。
 * 旧版阅读器 的 `ReplacePreview` 同样带超时，只是它做成了异步 + 截断。
 * 这里用一个独立线程执行，超时就放弃并把线程丢弃 ——
 * **不能**用协程超时：`Regex.replace` 不响应协程取消，卡住的是整个调度线程。
 */
object ReplacePreview {

    /** 单次预览的时限。超过就认为规则有问题。 */
    private const val TIMEOUT_MS = 1_000L

    /** 输入/输出都截断，避免一屏塞不下。 */
    const val MAX_PREVIEW_LENGTH = 400

    /** 默认示例文本：包含常见的广告/水印/空行，方便一进来就能试出效果。 */
    val DEFAULT_SAMPLE = """
        |　　“收旧彩电，旧冰箱，旧空调。”
        |　　安海市城中村，男子响亮的吆喝声在狭小的巷子里响起。
        |本站域名 www.example.com 请勿相信正文中的任何广告
        |　　“靓仔，二手车老娘们收不收？”
    """.trimMargin()

    sealed interface Result {
        /** 替换成功；[output] 已截断。 */
        data class Ok(val output: String, val truncated: Boolean) : Result

        /** 正则语法错误。 */
        data class InvalidRegex(val message: String) : Result

        /** 超时（多半是灾难性回溯）。 */
        data object Timeout : Result
    }

    // 异常不是「被吞掉」而是被翻译成用户可见的 Result：
    // ExecutionException 包着真正的正则错误，取根因的 message 展示。
    // detekt 的 SwallowedException 识别不了这种用法，这里显式豁免。
    @Suppress("SwallowedException")
    fun apply(rule: ReplaceRule, sample: String): Result {
        if (rule.pattern.isEmpty()) return Result.Ok(sample, truncated = false)

        if (rule.isRegex) {
            runCatching { Regex(rule.pattern) }
                .onFailure { return Result.InvalidRegex(it.message ?: "正则不合法") }
        }

        // 独立单线程：超时后直接 shutdownNow，不会拖累其他任务
        val executor = Executors.newSingleThreadExecutor()
        var future: java.util.concurrent.Future<String>? = null
        return try {
            future = executor.submit<String> {
                if (rule.isRegex) {
                    Regex(rule.pattern).toPattern().matcher(
                        io.shenread.core.model.settings.DeadlineText(
                            sample,
                            minOf(TIMEOUT_MS, rule.effectiveTimeoutMs),
                        ),
                    ).replaceAll(rule.replacement)
                } else {
                    sample.replace(rule.pattern, rule.replacement)
                }
            }
            val output = future.get(TIMEOUT_MS, TimeUnit.MILLISECONDS)
            Result.Ok(output.take(MAX_PREVIEW_LENGTH), output.length > MAX_PREVIEW_LENGTH)
        } catch (e: java.util.concurrent.TimeoutException) {
            future?.cancel(true)
            Result.Timeout
        } catch (e: java.util.concurrent.ExecutionException) {
            // detekt 的 SwallowedException 要求原始异常被「用掉」：
            // 这里把根因消息拼进结果，用户能看到真正的错误而不是笼统提示。
            val cause = generateSequence<Throwable>(e) { it.cause }.last()
            if (cause is io.shenread.core.model.settings.ReplacementTimeoutException) {
                Result.Timeout
            } else {
                Result.InvalidRegex(cause.message ?: cause.toString())
            }
        } finally {
            executor.shutdownNow()
        }
    }
}
