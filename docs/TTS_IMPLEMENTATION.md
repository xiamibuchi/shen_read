# 系统听书方案

本说明汇总系统听书的设计和实现边界；具体行为以当前源码和测试为准。

## 当前能力

- 选择已安装的 Android TTS 引擎和音色；跟随系统引擎、默认中文音色；区分需联网与本地语音。刷新列表及打开系统语音设置。
- 独立试听；试听暂停书籍，保留书籍位置，结束后由用户继续听书。
- 0.5–3.0 倍语速、步长 0.1；引擎、音色、语速保存在 DataStore，重启后保留。
- 15/30/60/90 分钟定时，或本章读完暂停；可取消。使用单调时钟计算截止时间，包含锁屏休眠时间；计时器不跨服务重建恢复。
- 上一句、下一句、上一章、下一章；暂停状态跳转也更新原文位置，不启动播报。正文按窗口加载，自动跨窗口、跨章。
- 前台媒体通知、系统 MediaSession、锁屏和耳机/蓝牙媒体键：播放、暂停、前后句、停止；通知正文返回正在听的书。
- 临时失去音频焦点（包括要求降低音量的导航提示）暂停，恢复焦点后续播；手动操作、定时到期、永久失去焦点或耳机断开后，取消自动续播。

## 组件与边界

| 组件 | 责任 |
|---|---|
| ReadAloudSheet / ReadAloudViewModel | 设置、试听和播放入口；列举设备引擎/音色 |
| ReadAloudSettingsStore / Repository | 保存引擎包名、音色 ID、语速，不保存引擎对象 |
| ReadAloudService | 独立于阅读界面的前台服务；主线程命令队列和生命周期 |
| ReadAloudController | Android 无关的会话：加载、分句、导航、原文定位、计时、取消和过期回调过滤 |
| SystemSpeechDriver | 包装 Android TextToSpeech；初始化超时/取消清理、音色/语速和引擎回调 |
| ReadAloudMedia | AudioFocus、MediaSession、媒体通知、耳机断开广播和有时限的唤醒锁 |
| ReadAloudStateHolder | 进程内可观察状态；持久进度由原有 LocalBookRepository 负责 |

直接使用原生 MediaSession：系统 TTS 直接输出声音，目前没有音频文件队列，不增加音频文件播放器依赖。每次最多提交 2000 个 UTF-16 单元，且不超过引擎运行时上限；超长句不切开代理对。

Android 的媒体键会话选择依据实际播放进程 UID；TTS 声音在引擎进程播放，单设 MediaSession 可能显示锁屏卡片却收不到耳机键。因此获取/重新获取焦点时，应用自身仅播放一次 100 ms 的零 PCM，250 ms 后释放 AudioTrack；暂停或销毁立即释放。没有循环静音或音频文件缓存。依据见 [AOSP MediaSessionStack](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/services/core/java/com/android/server/media/MediaSessionStack.java) 的 updateMediaButtonSessionIfNeeded / findMediaButtonSession；设备测试覆盖系统分发暂停键。

## 位置一致性

正文、替换映射和窗口仍由 LoadChapterUseCase 提供。分句的展示偏移经过 TextOffsetMap 映射，以同一份 ReadingLocator 保存原文版本、全书/章内偏移、原文引用和上下文；没有为听书另建页码或合成音频时间进度。

引擎支持范围回调时，使用回调的原文位置驱动页面跟随和高亮；不支持时保留句级位置。句边界、暂停、切引擎和停止保存位置，长句内按字符间隔保存。朗读或暂停听书时，分页跟随产生的页首回调不会覆盖精确听书位置；此时加书签使用听书锚点。停止会话后恢复普通阅读进度保存。

暂停/跳转/切引擎/停止使旧命令失效；异步加载和引擎回调必须匹配当前会话代次和 utterance ID，避免旧引擎播完后错误跳章。协程取消单独传播，初始化超时、缺中文语音包、失效音色与焦点获取失败显示可恢复错误。

## 验证边界

控制器用可控的假引擎测试分句、跨块跨章、范围定位、替换映射、暂停续播、切音色/语速、试听、定时与音频中断。Android 仪器测试通过仅在测试 APK 内的静音 PCM 引擎，验证真正的引擎发现、音色 ID、TextToSpeech 初始化和范围/完成回调；同时验证听书、分页和书签共享原文位置。

静音测试引擎不是中文合成实现，也不随应用发布。真实中文音色听感、厂商省电策略、实际有线/蓝牙耳机及长时间锁屏仍需在装有中文语音包的实体设备验收。系统引擎是否离线、可用音色和细粒度回调取决于用户安装的引擎。

模拟器另用测试 APK 的 FocusContenderService 模拟另一个前台应用获取临时/永久音频焦点，检查暂停、恢复和保持暂停。耳机物理断连不由普通 shell 伪造受保护的系统广播代替。

语音回归需区分静音测试引擎与真实中文语音、音频焦点、蓝牙和锁屏长时播放；历史测试不代表当前设备验收。

2026-11-21 的模拟器真实中文语音检查使用 Sherpa-ONNX 2.0.2 x86_64 TTS（Matcha icefall zh-baker），
仅作验收样本，不随应用发布。运行 `tools/testing/prepare-chinese-tts.ps1`，再运行
`tools/testing/run-subscription-checks.ps1 Speech`；可用 `analyze-chinese-speech.ps1` 与
`write-chinese-speech-review.ps1` 分析 WAV 并生成人工试听报告。
该轮通过 2 项设备检查，六段样本均非静音，首块 PCM 回调 46–79 ms（不含引擎初始化，不是扬声器延迟）。
开放听写只用于辅助复核，文字差异不是发音错误率；该轮未给自然度、多音字或英文读音打分。
