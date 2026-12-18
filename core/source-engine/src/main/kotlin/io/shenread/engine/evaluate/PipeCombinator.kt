package io.shenread.engine.evaluate

/**
 * `&&` / `||` / `%%` 三种组合语义。
 *
 * 语义照抄旧实现（`AnalyzeByJSoup` / `AnalyzeByXPath` / `AnalyzeByJSonPath` 三处一致）：
 *
 * - `&&` 并集：逐段求值，全部结果按顺序拼接
 * - `||` 首个非空：逐段求值，**命中第一个非空就停**
 * - `%%` 交错：逐段求值，然后按索引列优先交错（第 0 段[0]、第 1 段[0]、…、第 0 段[1]…）
 *
 * `%%` 是书源作者用来「把三个列表拼成多字段记录」的惯用法，
 * 顺序搞反会让搜索结果整体错位，所以单独抽出来并配了测试。
 */
internal object PipeCombinator {

    fun <T> combine(segments: List<String>, operator: String?, evaluate: (String) -> List<T>): List<T> {
        val results = ArrayList<List<T>>()
        for (segment in segments) {
            val result = evaluate(segment)
            if (result.isNotEmpty()) {
                results += result
                if (operator == OP_OR) break
            }
        }
        if (results.isEmpty()) return emptyList()

        return if (operator == OP_CROSS) cross(results) else results.flatten()
    }

    private fun <T> cross(results: List<List<T>>): List<T> {
        val out = ArrayList<T>()
        for (i in results[0].indices) {
            for (list in results) {
                if (i < list.size) out += list[i]
            }
        }
        return out
    }

    const val OP_AND = "&&"
    const val OP_OR = "||"
    const val OP_CROSS = "%%"
}
