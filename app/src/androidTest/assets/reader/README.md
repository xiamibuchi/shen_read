# EPUB 块尾触摸回归样书

scroll-edge.epub 来自 tools/testing/release-scroll-profile.mjs 的 generate 命令，正文为项目自行生成的测试文字，不含外部图书内容。

四章段落数为 1400、1400、24、24，每段带有 C01P0001 等唯一标记；前两章触发分块，第三、四章保留短资源。用于复现搜索 C01P0082 后连续上滑无法越过 P84/P85，以及搜索 C01P1398 后无法跨章的问题。

与修复前 Release 性能报告使用同一 EPUB 文件。测试通过原生系统触摸注入驱动 AndroidView／WebView，断言跨块、跨章、反向滚动、原始资源坐标和重建后的进度；不是只在 Compose 列表上验证一个模拟回调。
