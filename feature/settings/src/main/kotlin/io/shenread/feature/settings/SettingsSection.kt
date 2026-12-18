package io.shenread.feature.settings

enum class SettingsSection(val title: String, val summary: String) {
    APPEARANCE("应用外观", "动态取色与界面颜色"),
    READING("阅读与显示", "默认字号、行距、主题与正文处理"),
    ALOUD("朗读", "语速、语音引擎与声音"),
    TRANSLATION("翻译服务", "OpenAI 兼容接口、Google 翻译与自动翻译"),
    DICTIONARY("离线词典", "下载、更新或导入 MDict 词典"),
    SOURCES("书源与规则", "管理书源、导入书源与替换规则"),
    DOWNLOADS("下载", "下载任务与同时下载数量"),
    STORAGE("存储与缓存", "查看占用、按类型或图书清理缓存"),
    BACKUP("备份与恢复", "图书备份、阅读数据与独立书源备份"),
    SYNC("阅读同步", "云盘连接、阅读进度与同步状态"),
    LAN("局域网与网页阅读", "设备互传、网页管理与跨端接续"),
    PRIVACY("私密内容", "密码、生物识别与私密内容解锁"),
}
