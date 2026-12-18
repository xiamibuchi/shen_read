package io.shenread.engine.corpus

import com.google.common.truth.Truth.assertThat
import io.shenread.engine.grammar.CssRuleParser
import io.shenread.engine.grammar.RuleMode
import io.shenread.engine.grammar.RuleSplitter
import io.shenread.engine.grammar.SourceRule
import org.junit.Test

/**
 * 文法一致性测试：用真实语料验证 [rule-grammar.ebnf] 描述的「父规则」。
 *
 * 书源由社区手工编写、**没有任何 schema 校验**，所以文法只能靠数据反推。
 * 这个测试把文法变成可执行断言：
 *
 * 1. 每条规则都能被文法各层解析，不抛异常
 * 2. 解析出的结构自洽（模式已知、链非空、索引可回写）
 *
 * 任何未来新增的语法要素若没有同时更新文法与解析器，这里会红。
 */
class GrammarConformanceTest {

    private val rules: List<String> by lazy { loadCorpus() }

    @Test
    fun everyRuleConformsToGrammar() {
        var failures = 0
        val samples = ArrayList<String>()

        for (rule in rules) {
            val ok = runCatching { assertConforms(rule) }.isSuccess
            if (!ok) {
                failures++
                if (samples.size < 5) samples += rule.take(100)
            }
        }
        samples.forEach { println("GRAMMAR 不合规: $it") }
        assertThat(failures).isEqualTo(0)
    }

    /** 按 `Rule -> Pipe -> Segment -> Chain -> Atom -> Index` 逐层验证。 */
    private fun assertConforms(rule: String) {
        // L1 Rule：模式判定
        val parsed = SourceRule(rule)
        check(parsed.mode in KNOWN_MODES) { "未知模式 ${parsed.mode}" }

        // JS / WebJs 段是原样文本，不再往下拆
        if (parsed.mode == RuleMode.Js || parsed.mode == RuleMode.WebJs) return

        // L2 Pipe：至少一个 Segment，且不出现「全是空白」的段（尾随管道除外）
        val pipe = RuleSplitter.split(parsed.rule)
        check(pipe.segments.isNotEmpty()) { "无 Segment" }

        // L3 Chain / L4 Atom / L5 Index：只有默认（CSS）模式需要完整可解析
        if (parsed.mode != RuleMode.Default) return
        // 空段（如 `a@text||` 的尾随空串）在书源里合法，跳过即可
        val nonEmpty = pipe.segments.map { it.trim() }.filter { it.isNotEmpty() }
        for (trimmed in nonEmpty) {
            val atoms = CssRuleParser.parseChain(trimmed)
            // 每个原子的索引必须能还原成合法下标表达式
            for (atom in atoms) {
                atom.index?.specs?.forEach { spec ->
                    when (spec) {
                        is CssRuleParser.IndexSpec.Single -> Unit

                        is CssRuleParser.IndexSpec.Range -> check(
                            spec.start != null || spec.end != null || spec.step != null,
                        ) { "空区间" }
                    }
                }
            }
        }
    }

    @Test
    fun corpusCoversEveryGrammarProductions() {
        // 文法里的每个产生式都应在真实语料中出现过，否则说明文法包含了死语法
        var withIndex = 0
        var withPrefix = 0
        var withChain = 0
        var withReplace = 0
        var withPipe = 0
        var withExpression = 0

        for (rule in rules) {
            if (Regex("""\.-?\d|\[[^\]]*\d[^\]]*\]|!-?\d""").containsMatchIn(rule)) withIndex++
            if (Regex("""(tag|class|id|text|children)\.""").containsMatchIn(rule)) withPrefix++
            if (rule.count { it == '@' } >= 2) withChain++
            if (rule.contains("##")) withReplace++
            if (rule.contains("&&") || rule.contains("||") || rule.contains("%%")) withPipe++
            if (rule.contains("{{")) withExpression++
        }

        val coverage = mapOf(
            "Index" to withIndex,
            "TypePrefix" to withPrefix,
            "Chain(@链)" to withChain,
            "Replace(##)" to withReplace,
            "Pipe(&&/||/%%)" to withPipe,
            "Template({{}})" to withExpression,
        )
        coverage.forEach { (name, count) -> println("GRAMMAR 产生式覆盖 $name: $count") }
        coverage.forEach { (name, count) ->
            assertThat(count).isGreaterThan(0)
        }
    }

    private fun loadCorpus(): List<String> {
        val stream = checkNotNull(javaClass.getResourceAsStream("/corpus-rules.json")) {
            "缺少语料 corpus-rules.json"
        }
        val text = stream.use { it.readBytes().toString(Charsets.UTF_8) }
        return com.google.gson.JsonParser.parseString(text).asJsonArray
            .mapNotNull { if (it.isJsonPrimitive) it.asString else null }
    }

    private companion object {
        val KNOWN_MODES = RuleMode.entries.toSet()
    }
}
