# 词典维护与发布

当前只维护 **汉汉、汉英、英汉**，日汉已取消。维护方编辑并独立发布，阅读器只读查询。

目录只保留 `data/`、`README.md` 和 `FORMAT.md`。工具所需的许可模板位于 `tools/licenses/`，正式词典的许可随各自数据保存。

## 保存内容

按用户最新决定，维护目录只保留三本最终词典。先应用原排除状态、过滤无解释条目，再删除全部来源候选库、原始额外字段、参考名单、字段溯源、审核记录及排除标记。维护备份同步使用相同范围，不保留旧数据副本。

词典正文中的词头、别名和义项保留；汉英词条的拼音读音及其义项引用已移除，其他读音和例句原文保留。随词典生成所需的最小来源 ID、来源声明和许可文件保留；不再维护来源正文、逐字段来源或历史 ID 对应表。

- 维护主数据：`dictionaries/data/`，分片 UTF-8 `JSONL.gz`，每行仅含 `{entry}`。
- 根清单：`manifest.json`，`maintenanceProfile=final-dictionaries-only`，记录文件散列和词条数量。
- 发布产物：`build/dictionaries/releases/{zh-zh,zh-en,en-zh}.dictpack`，普通 ZIP，包含独立只读 SQLite、清单及必要许可。
- 发布索引：同目录 `index.json`，包含版本、数量、大小及散列。
- 维护备份：同目录 `maintenance-v4.source.zip`，只包含当前最终维护数据，可独立重建三本词典。

```text
dictionaries/data/
  manifest.json
  dictionaries/{zh-zh,zh-en,en-zh}/
    manifest.json
    entries/part-*.jsonl.gz
    licenses/
```

## 维护命令

在仓库根目录执行，只依赖 Python 标准库。

```powershell
uv run python tools/dictionary_workspace.py verify
# 预览汉英词条拼音清理；追加 --apply 才会写入维护数据
uv run python tools/remove_zh_en_pinyin.py
uv run python tools/dictionary_workspace.py find en-zh café
uv run python tools/dictionary_workspace.py upsert en-zh path/to/entry.json
uv run python tools/dictionary_workspace.py upsert en-zh path/to/entry.json --excluded
uv run python tools/dictionary_workspace.py build --output build/dictionaries/releases-v5 --data-version 5
uv run python tools/dictionary_workspace.py build --dictionary en-zh --output build/dictionaries/en-zh-v5 --data-version 5
uv run python tools/dictionary_workspace.py archive --output build/dictionaries/maintenance-v5.source.zip
```

`upsert` 直接维护最终条目，不产生审核或来源过程记录。在当前模式中 `--excluded` 表示直接移除该 ID 的条目，不保存排除标记；`--included` 与普通写入相同。删除后不保留阻止未来重新加入的记录。

每个 `entry` 按 [FORMAT.md](FORMAT.md) 保存，ID 保持稳定；发布时确定性缩短长 ID，不再另存 ID 映射。正式词典与图书、书源及阅读进度数据库分开。

`retain_final_dictionaries.py` 是从原完整维护目录切换到当前范围的工具：先过滤排除项，再只保留最终条目；重建结果逐字节一致后替换主数据与备份。原来源转换、字段去重及过程清理工具仅用于历史流程，当前维护入口统一使用 `dictionary_workspace.py`。

## 阅读器使用

每本词典独立安装和更新，暂不抽公共拼音库。建议解压至应用私有目录 `filesDir/dictionaries/<dictionaryId>/<dataVersion>/dictionary.sqlite`，校验散列与 SQLite 后原子切换，使用只读连接。

Android 阅读器已随应用打包三本 v4 词典，首次查词解压校验后在应用内只读查询，具体见 [阅读中查词](../docs/DICTIONARY_LOOKUP.md)。百度、必应保留为用户主动点击的浏览器在线入口。格式测试使用临时生成的自编数据，不在维护目录保存样例或历史资料。
