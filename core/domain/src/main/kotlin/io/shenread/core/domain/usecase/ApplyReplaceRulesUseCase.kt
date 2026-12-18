package io.shenread.core.domain.usecase

import io.shenread.core.contracts.repository.ReplaceRuleRepository
import io.shenread.core.model.book.TextEdit
import io.shenread.core.model.book.TextOffsetMap
import io.shenread.core.model.settings.DeadlineText
import io.shenread.core.model.settings.ReplaceRule
import io.shenread.core.model.settings.ReplacementTimeoutException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import javax.inject.Inject

/**
 * 把用户配置的替换规则作用到正文上。
 *
 * 两个必须遵守的约束：
 * - **规则按 sortOrder 顺序依次应用**：后面的规则看到的是前面处理过的文本，
 *   顺序颠倒会得到不同结果（例如先删水印再去空行，与反过来不一样）
 * - **单条规则出错不影响其它规则**：用户写的正则可能不合法，
 *   跳过它继续，而不是让整段正文变成空
 */
class ApplyReplaceRulesUseCase @Inject constructor(private val replaceRuleRepository: ReplaceRuleRepository) {
    suspend fun hasContentRules(sourceUrl: String?, bookName: String? = null): Boolean =
        sourceUrl?.startsWith("loc_book") != true &&
            replaceRuleRepository.getEnabledFor(sourceUrl.orEmpty()).any {
                it.scopeContent && it.pattern.isNotEmpty() &&
                    it.appliesTo(sourceUrl, bookName)
            }

    /** 每轮在当前输入上记录编辑区间，再组合映射，保持原有整章与捕获组替换语义。 */
    suspend fun withMapping(text: String, sourceUrl: String?, bookName: String? = null): Pair<String, TextOffsetMap> =
        withContext(Dispatchers.Default) {
            if (sourceUrl?.startsWith("loc_book") == true) return@withContext text to TextOffsetMap()
            val rules = replaceRuleRepository.getEnabledFor(sourceUrl.orEmpty()).filter {
                it.scopeContent && it.pattern.isNotEmpty() && it.appliesTo(sourceUrl, bookName)
            }
            var result = text
            val stages = mutableListOf<List<TextEdit>>()
            for (rule in rules) {
                currentCoroutineContext().ensureActive()
                mappedRule(result, rule)?.let { (output, edits) ->
                    result = output
                    if (edits.isNotEmpty()) stages += edits
                }
            }
            result to TextOffsetMap(stages)
        }

    private suspend fun mappedRule(text: String, rule: ReplaceRule): Pair<String, List<TextEdit>>? = try {
        val pattern = if (rule.isRegex) rule.pattern else Regex.escape(rule.pattern)
        val matcher = Regex(pattern).toPattern().matcher(DeadlineText(text, rule.effectiveTimeoutMs))
        val output = StringBuffer()
        val edits = mutableListOf<TextEdit>()
        var lastEnd = 0
        while (matcher.find()) {
            currentCoroutineContext().ensureActive()
            val oldLength = output.length
            val replacement = if (rule.isRegex) {
                rule.replacement
            } else {
                java.util.regex.Matcher.quoteReplacement(
                    rule.replacement,
                )
            }
            matcher.appendReplacement(output, replacement)
            check(output.length <= OUTPUT_LIMIT && edits.size < EDIT_LIMIT) {
                "替换结果过大，请关闭或调整正文替换规则后重试"
            }
            edits +=
                TextEdit(matcher.start(), matcher.end(), output.length - oldLength - (matcher.start() - lastEnd))
            lastEnd = matcher.end()
        }
        matcher.appendTail(output)
        check(output.length <= maxOf(OUTPUT_LIMIT, text.length)) { "替换结果过大，请调整正文替换规则" }
        output.toString() to edits
    } catch (_: ReplacementTimeoutException) {
        null // Do not commit partial text or mappings.
    } catch (_: IllegalArgumentException) {
        null // Malformed regex or replacement: keep the input and its existing map.
    } catch (_: IndexOutOfBoundsException) {
        null // A replacement can refer to a capture group which does not exist.
    }

    private companion object {
        const val OUTPUT_LIMIT = 2 * 1024 * 1024
        const val EDIT_LIMIT = 200000
    }

    /** 作用目标：正文 / 标题 / 书源信息。同一条规则可能只对其中一部分生效。 */
    enum class Target { Content, Title, Source }

    suspend operator fun invoke(
        text: String,
        sourceUrl: String?,
        target: Target = Target.Content,
        bookName: String? = null,
    ): String {
        if (text.isEmpty() || sourceUrl?.startsWith("loc_book") == true) return text

        val rules = replaceRuleRepository.getEnabledFor(sourceUrl.orEmpty())
            .filter { it.matches(target) && it.appliesTo(sourceUrl, bookName) }
        if (rules.isEmpty()) return text

        var result = text
        for (rule in rules) {
            result = applyOne(result, rule)
        }
        return result
    }

    private fun ReplaceRule.matches(target: Target): Boolean = when (target) {
        Target.Content -> scopeContent
        Target.Title -> scopeTitle
        Target.Source -> scopeSource
    }

    /** 单条规则；失败时原样返回，保证正文不会因为一条坏规则变空。 */
    fun applyOne(text: String, rule: ReplaceRule): String {
        if (rule.pattern.isEmpty()) return text
        return runCatching {
            if (rule.isRegex) {
                Regex(rule.pattern).toPattern().matcher(DeadlineText(text, rule.effectiveTimeoutMs))
                    .replaceAll(rule.replacement)
            } else {
                text.replace(rule.pattern, rule.replacement)
            }
        }.getOrDefault(text)
    }
}
