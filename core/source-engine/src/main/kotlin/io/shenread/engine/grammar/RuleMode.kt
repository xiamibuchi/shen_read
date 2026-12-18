package io.shenread.engine.grammar

/**
 * 规则求值模式。
 *
 * 与旧项目 `AnalyzeRule.Mode` 一一对应，顺序也不改 —— 枚举序在旧代码里被序列化过。
 */
enum class RuleMode {
    /** 默认走 CSS 选择器（jsoup）。 */
    Default,

    XPath,

    Json,

    /** `@js:` / `<js></js>` —— 在 Rhino 里执行。 */
    Js,

    /** 纯正则模式（规则以 `:` 开头时）。 */
    Regex,

    /** `@webjs:` —— 在 WebView 里执行。 */
    WebJs,
}
