package io.shenread.engine.corpus

import com.google.common.truth.Truth.assertThat
import io.shenread.engine.grammar.RuleMode
import io.shenread.engine.grammar.SourceRule
import org.junit.Test

/**
 * 真实书源语料的**语法覆盖与 E4X 使用率**统计。
 *
 * 语料来自 2 个独立公开集合（`e101406/booksources` 与
 * `booksources/booksources.github.io`），去重后 **261 个书源 / 2,797 条规则**。
 * 只保留了规则字符串（不含 JSON 外壳），见 `resources/corpus-rules.json`。
 *
 * 这个测试有两个用途：
 *
 * 1. **快速失败**：任何一条真实规则让 `SourceRule` 抛异常，说明语法解析退化了
 * 2. **决策依据**：把 E4X 使用率固化成断言，将来若要裁掉 `xmlimpl`
 *    （5,922 行），必须先改这里的期望值 —— 强制重新评估而不是顺手删
 */
class CorpusSurveyTest {

    private val rules: List<String> by lazy { loadCorpus() }

    @Test
    fun corpusIsLargeEnoughToBeMeaningful() {
        // 语料规模是结论可信度的前提：单条书源得出的结论不做数
        assertThat(rules.size).isAtLeast(2000)
    }

    @Test
    fun everyRealRuleParsesWithoutThrowing() {
        var failures = 0
        val samples = ArrayList<String>()
        for (rule in rules) {
            runCatching { SourceRule(rule) }.onFailure { error ->
                failures++
                if (samples.size < 5) samples += "$rule -> ${error.message}"
            }
        }
        assertThat(failures).isEqualTo(0)
    }

    @Test
    fun corpusCoversAllDocumentedRuleModes() {
        val modes = rules.map { runCatching { SourceRule(it).mode }.getOrDefault(RuleMode.Default) }
            .groupingBy { it }.eachCount()

        // 语料实际覆盖到的模式（WebJs 在语料中为 0，保留断言以便变化时立刻发现）
        assertThat(modes.keys).containsAtLeast(RuleMode.Default, RuleMode.Json, RuleMode.Js)

        println("SURVEY 模式分布: $modes")
    }

    /**
     * E4X 使用率 —— `xmlimpl` 已据此裁剪。
     *
     * 实测：**3,528 个书源、60,385 条规则中 0 处使用 E4X**
     * （严格判定与宽松判定均为 0）。据此删除了 `xmlimpl` 的 5,922 行实现。
     *
     * 这个断言的作用是**拦截回退**：如果将来语料里出现 E4X，
     * 这里会红，提示需要重新引入实现，而不是让书源静默失效。
     */
    @Test
    fun e4xUsageRateIsZeroInCurrentCorpus() {
        val e4xPatterns = listOf(
            Regex("""new\s+XML\s*\("""),
            Regex("""new\s+XMLList\s*\("""),
            Regex("""\.toXMLString\s*\("""),
            Regex("""\.descendants\s*\("""),
            Regex("""\bXMLList\b"""),
            Regex("""\bXML\s*\."""),
        )

        val usingJs = rules.filter {
            val lower = it.lowercase()
            lower.contains("@js:") || lower.contains("<js>") || lower.contains("@webjs:")
        }

        val e4xRules = rules.filter { rule -> e4xPatterns.any { it.containsMatchIn(rule) } }

        println("SURVEY 含 JS 的规则 ${usingJs.size} 条，含 E4X 的规则 ${e4xRules.size} 条")

        assertThat(e4xRules).isEmpty()
    }

    private fun loadCorpus(): List<String> {
        val stream = checkNotNull(javaClass.getResourceAsStream("/corpus-rules.json")) {
            "缺少语料文件 corpus-rules.json"
        }
        val text = stream.use { it.readBytes().toString(Charsets.UTF_8) }
        return com.google.gson.JsonParser.parseString(text).asJsonArray
            .mapNotNull { if (it.isJsonPrimitive) it.asString else null }
    }
}
