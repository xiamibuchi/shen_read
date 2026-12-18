// No book document is attached to this trusted converter page.
window.addEventListener('unhandledrejection', event => MobiOutput.fail(String(event.reason)))
window.addEventListener('error', event => MobiOutput.fail(String(event.message)))
import('./converter.js').catch(error => MobiOutput.fail(
    '无法加载 MOBI 转换器，请更新 Android System WebView 后重试：' + error.message))
