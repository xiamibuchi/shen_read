package io.shenread.engine.evaluate

/**
 * 正则规则求值。
 *
 * 规则形如 `regex1&&regex2&&regex3`：逐级用正则筛选，
 * **前一级把所有匹配片段拼接后**再喂给下一级；最后一级返回各分组。
 *
 * 这个「拼接所有匹配」的行为很容易被忽略：如果写成「只取第一个匹配」，
 * 多结果列表（搜索页、目录页）会从第 N 条开始丢数据。
 */
object RegexRule {

    fun evaluate(content: String, rule: String): List<String> {
        val levels = rule.split("&&")
        return matchChain(content, levels, 0) ?: emptyList()
    }

    private fun matchChain(text: String, levels: List<String>, index: Int): List<String>? {
        if (index >= levels.size) return null
        val regex = runCatching { Regex(levels[index]) }.getOrNull() ?: return null
        val matches = regex.findAll(text).toList()
        if (matches.isEmpty()) return null

        if (index == levels.lastIndex) {
            return matches.flatMap { match ->
                match.groupValues.filter { it.isNotEmpty() }
            }
        }

        val joined = matches.joinToString("") { it.value }
        return matchChain(joined, levels, index + 1)
    }
}
