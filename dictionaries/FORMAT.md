# Basic Dictionary 格式 v1

最终维护工作区位于 `dictionaries/data/`，只保留三本最终词典，使用每行仅含 `entry` 的 JSONL.gz 记录，不再保存审核或排除标记；由 `dictionary_workspace.py` 投影为本文的 Basic Dictionary 条目并生成独立 SQLite/`.dictpack`。维护工作区不是可直接交给 `dictionary_pack.py` 的未封装源目录，详见 [README.md](README.md)。

状态：当前维护汉汉、汉英、英汉三本最终词典，本文的 .dictpack 用于维护和导出。Android 安装与下载使用 MDict，见 [词典发布](README.md#导出和发布-mdict)。

## 1. 三层格式

| 用途 | 格式 | 主数据与职责 |
| --- | --- | --- |
| 维护、版本管理、跨技术栈交换 | UTF-8 manifest.json + entries/*.jsonl + licenses/*.txt | JSONL 是条目主数据，可读可比较，可独立增删改 |
| 应用查询 | 单词库独立 dictionary.sqlite | 保存完整条目 JSON 和索引，以只读连接使用 |
| 发布、安装、迁移 | 普通 ZIP，扩展名 .dictpack | 清单、SQLite 和许可文件；不重复放入 JSONL |

一包一词库、一种语言方向；同一方向可以有多个词库。文件不保存 Android 包名、UID、设备路径、书籍 ID；任何支持该格式的应用均可自行安装同一个包。

源目录仅需包括：

```text
manifest.json
entries/
  basic.jsonl
  other-shard.jsonl
licenses/
  source-license.txt
```

所有 JSON 使用 UTF-8，无 BOM，不允许重复字段、NaN、Infinity、注释或未知字段。可选字段没有值时省略，不使用 null。JSONL 每行一个完整对象，不允许空行；单行上限 64 KiB（含换行），单包上限 500,000 条。文件名不参与条目身份，ID 在整包内唯一。

## 2. 源清单

实际清单位于 `data/dictionaries/{zh-zh,zh-en,en-zh}/manifest.json`。

| 字段 | 规则 |
| --- | --- |
| format | 固定 basic-dictionary |
| formatVersion | 整数 1，交换结构版本 |
| dictionaryId | 永久稳定的词库标识，例如 example.zh-zh；不因发新版而变化 |
| name | 名称，非空，最多 200 码点 |
| dataVersion | 正整数，同一词库每次正式发布严格递增，与 APK 版本无关 |
| versionName | 可选，便于显示的版本名，最多 100 码点 |
| sourceLanguage / targetLanguage | en/zh、zh/en、zh/zh、ja/zh 四种组合 |
| sampleData | 可选布尔值；演示数据必须为 true |
| sources | 非空来源列表，结构见下文 |

所有稳定 ID（词库、条目、读音、释义、来源）匹配 `[A-Za-z0-9][A-Za-z0-9._:-]{0,127}`，不依赖数据库行号或列表下标。条目 ID 在单词库内唯一，读音/释义 ID 各自在单条目内唯一，来源 ID 在清单内唯一。

每个来源必须有 `id, name, license, attribution, licenseFiles`，可选 `url`（HTTPS）。

- license：许可标识，优先使用 SPDX 标识，无法对应时使用 LicenseRef-... 并附实际说明。
- attribution：必须保留的来源/署名文本；不是只给仓库链接。
- licenseFiles：非空、去重的许可路径列表，仅允许 `licenses/[A-Za-z0-9][A-Za-z0-9._-]*.txt` 这一层文件，按完整文件名匹配。文件须为非空 UTF-8，每份不超过 1 MiB。
- 可用多个来源；每条记录以 sourceRefs 引用来源 ID。许可字段记录已有授权，不会自动授予数据使用权。

## 3. 条目

必填：

| 字段 | 类型与含义 |
| --- | --- |
| id | 稳定条目标识 |
| headword | 原始词头，非空，最多 200 码点 |
| aliases | 字符串列表，可空；显式别名、异体词形等 |
| readings | 读音对象列表，可空 |
| senses | 短释义对象列表，可空 |
| sourceRefs | 非空来源 ID 列表，每个 ID 必须已声明 |

可选 `character` 为单字资料；读音、释义、单字资料至少有一项非空。列表顺序控制展示，关联使用稳定 ID。

英文词形合并扩展：可选 `forms` 保存已合并的词形及其 `kinds`（复数、过去式等）；每个词形也必须在 `aliases` 中以便查询。读音可选 `form` 指向对应词头或别名，避免将 went 的读音误标为 go 的读音。客户端需支持该扩展；未实现时不应将这些读音无差别显示为词头读音。

读音对象：必填 `id, scheme, text`，可选 `region`。scheme 为 pinyin、ipa、phonetic、kana、zhuyin、romaji 之一，text 最多 200 码点，region 为展示用地域文本，最多 50 码点。`phonetic` 表示来源提供但未经核验为标准 IPA 的原始标音（例如 ECDICT），不推断英音或美音；客户端须识别这一扩展标记。拼音声调直接保留在文本中。

释义对象：必填 `id, readingIds, gloss`，可选 `partOfSpeech`。gloss 为纯文本短释义（最多 4096 码点），词性为非空展示文本（最多 50 码点）。不存 HTML。readingIds 可包含多个已存在的读音 ID；空数组表示来源未限定对应读音，按词条级展示，不表示每个读音均适用。一个读音可对应多个释义。

单字资料：非空对象，可包含 `radical, strokes, structure, simplified, traditional`。

- headword 必须恰为一个 Unicode 标量值，支持扩展区字，不以 UTF-16 长度判断。
- radical、structure 为文本（最多 100 码点），strokes 为正整数。
- simplified、traditional 均为去重的单字符列表，可一对多；不强制补齐，也不自动推导。
- 未知资料省略；不填写猜测值，不用空字符串表示未知。

所有字符串必须非空且不能仅由第 4 节规定的空白字符组成。禁止 U+0000–U+001F 控制字符及代理码点。字符串列表不能含重复值；未单独指定长度的字符串最多 4096 码点。字段缺失、引用不存在的读音或来源、重复 ID、未知字段及未知格式版本均拒绝构建。

## 4. 查询键

源文本原样保存。独立生成检索键，顺序为：

1. 去掉两端 Unicode White_Space：U+0009–000D、0020、0085、00A0、1680、2000–200A、2028、2029、202F、205F、3000。
2. Unicode NFC 规范化。
3. 仅把 ASCII A–Z 转为 a–z；其他字符保持不变。

索引词头、aliases、character 中的简繁形式、scheme=kana 的读音。拼音和 IPA 第一版仅展示，不自动加入查词索引。除上述规则外，不进行 NFKC、日文假名折叠、简繁转换或通用大小写折叠，其他变体必须显式写入 aliases。

一个键可以对应多个条目。按键去重但不合并词条；查询时保留全部候选。汉英词库必须具有英文释义，不能用英汉释义的机械反查替代。

## 5. SQLite v1

数据库标记：`PRAGMA application_id=0x42444943`（BDIC，与 Android 包名无关），`PRAGMA user_version=1`。只使用 SQLite 基础功能，无 FTS、扩展或外部词典引擎。

```sql
CREATE TABLE dictionary_meta (
  key TEXT PRIMARY KEY, value TEXT NOT NULL
) WITHOUT ROWID;
CREATE TABLE entries (
  entry_id TEXT PRIMARY KEY,
  headword TEXT NOT NULL,
  payload_json TEXT NOT NULL
) WITHOUT ROWID;
CREATE TABLE lookup_keys (
  lookup_key TEXT NOT NULL,
  entry_id TEXT NOT NULL REFERENCES entries(entry_id),
  PRIMARY KEY (lookup_key, entry_id)
) WITHOUT ROWID;
```

默认二进制文本排序，不依赖系统语言排序规则。dictionary_meta 的 manifest 项保存规范化后的**源清单** JSON；entries.payload_json 保存完整条目对象，保持读音/释义关系和数组顺序。JSON 序列化为 UTF-8、键排序、紧凑输出；SQLite 中的 JSON 文本不含结尾换行。

精确查询先算查询键，再绑定参数：

```sql
SELECT e.payload_json
FROM lookup_keys AS k JOIN entries AS e ON e.entry_id = k.entry_id
WHERE k.lookup_key = ?
ORDER BY e.entry_id LIMIT ? OFFSET ?;
```

运行时按需取回条目，不全量解析 JSON。调用方使用只读模式打开独立文件；主键索引承担精确查询。第一版不建立释义全文索引，派生索引随新版完整重建。

## 6. 发布包

```text
example.zh-zh.dictpack  (ZIP/Deflate)
  manifest.json
  dictionary.sqlite
  licenses/*.txt
```

发布清单包含源清单全部字段，并增加：

- databaseVersion：SQLite 结构版本，整数 1，与 user_version 一致。
- entryCount：实际条目数。
- files：除 manifest.json 自身外的全部文件映射，每项为 `{bytes: 非负整数, sha256: 小写十六进制 SHA-256}`；必须包括数据库和所有被引用的许可文件。

构建完成后提交并关闭写入连接，通过 integrity_check 与 foreign_key_check，不携带 WAL/SHM/回滚日志。ZIP 文件名固定为相对路径；不包含绝对路径、父级穿越路径、嵌套归档或可执行安装脚本。

校验和用于检查内容完整性，不用于证明发布者身份。后续联网更新应从可信发布渠道获取包。包内清单和 SQLite 内的源清单须对应，不能只检查 ZIP CRC。

## 7. 独立更新约定

维护方通过修改 JSONL 发布完整包，阅读器没有用户词条修改层。格式版本、数据库版本、数据版本分开：未知结构版本拒绝安装；同 dictionaryId、同语言方向的新 dataVersion 替换旧版。词库 ID/语言方向改变时不能当作同库升级。

运行端后续按此约定实现：临时接收并限制解压大小，校验包中文件名/数量/长度/散列、版本与条目结构，检查 SQLite 与清单一致性；安装在私有持久目录，等待旧查询结束后关闭连接并切换有效版本。失败保留旧库，不能覆盖正在使用的数据库；不把词库放入缓存目录。不在本次格式工具中实现 Android 安装行为。

宿主启用顺序等设置单独保存，不写入词库。维护源和发布包均可整体复制给其他应用，不依赖当前阅读器。v1 暂不定义增量补丁、用户覆盖层、实时跨应用服务或网络查询协议。

## 8. 多语言维护与检索演进约定

统一格式与查询接口、各词库独立文件。英汉、汉英、汉汉、日汉由清单标明方向，应用层可按启用词库聚合结果，无需为了统一管理把所有语言写进一个物理数据库。不同来源的同词条先保留来源及各自释义；基础汉英库不以英汉释义的反向搜索替代。

共用 `readings[]`、`senses[]` 和显式读音关联；语言特有资料使用受控字段与类型校验。部首、笔画、结构仅用于单字。以后新增字段须明确格式版本和读取方支持，不向 v1 任意塞入无约束 `extra` 对象。不同数据源的解析及语言规范化留在维护端适配器中，转换为同一交换格式，不让运行端理解源文件细节。

当前工具已实现精确查词索引。后续搜索界面区分：阅读中选词先精确匹配；手动输入时可增加词头、别名前缀补全；拼音、假名、罗马字按明确规则生成独立查询键；释义全文与反向搜索单独启用。默认按当前方向及启用词库过滤、限制返回数量，不因输入 `p` 自动搜索所有语言和全部释义。原词形及读音展示文本保持不变，不能以拼音替换汉字词头。

全文索引与语言扩展索引按实际需求引入并升级数据库版本，验证目标 Android SQLite 能力后再依赖 JSON 查询、生成列或 FTS；当前运行包不依赖这些特性。具体基础结构与查询规范仍以本文 v1 定义为准。

当前维护数据只保留三本最终词典中有解释的条目，不保留参考名单、待补项、来源候选、审核和排除记录。

必要许可和署名随各词典保存；完整维护范围及命令见 [README.md](README.md)。
