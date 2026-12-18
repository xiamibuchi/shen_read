package io.shenread.feature.replace

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.shenread.core.contracts.repository.ReplaceRuleRepository
import io.shenread.core.model.settings.ReplaceRule
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class ReplaceViewModel @Inject constructor(private val repository: ReplaceRuleRepository) : ViewModel() {

    val rules: StateFlow<List<ReplaceRule>> = repository.observeAll()
        .catch { emit(emptyList()) }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(FIVE_SECONDS),
            initialValue = emptyList(),
        )

    private val _errors = Channel<String>(Channel.BUFFERED)
    val errors = _errors.receiveAsFlow()

    fun save(rule: ReplaceRule) {
        viewModelScope.launch {
            runCatching { repository.upsert(rule) }
                .onFailure { _errors.send(it.message ?: "保存失败") }
        }
    }

    fun setEnabled(rule: ReplaceRule, enabled: Boolean) = save(rule.copy(enabled = enabled))

    /** 分组视图：分组名 → 规则数；null 分组显示为「未分组」。 */
    val groups: StateFlow<List<Pair<String?, Int>>> = repository.observeAll()
        .catch { emit(emptyList()) }
        .map { list: List<ReplaceRule> ->
            list.groupingBy { it.group }.eachCount().entries
                .sortedBy { it.key ?: "" }
                .map { it.key to it.value }
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(FIVE_SECONDS),
            initialValue = emptyList(),
        )

    /** 新建分组：分组由规则派生，空分组存不下来，所以把未分组规则纳入（与旧版阅读器 一致）。 */
    fun createGroup(group: String) {
        val name = group.trim()
        if (name.isEmpty()) return
        viewModelScope.launch {
            runCatching { repository.createGroup(name) }
                .onFailure { _errors.send(it.message ?: "新建分组失败") }
        }
    }

    fun renameGroup(oldGroup: String, newGroup: String) {
        val target = newGroup.trim().ifBlank { null }
        viewModelScope.launch {
            runCatching { repository.renameGroup(oldGroup, target) }
                .onFailure { _errors.send(it.message ?: "重命名失败") }
        }
    }

    /** 移除分组：只把规则移出分组，规则本身保留。 */
    fun deleteGroup(group: String) {
        viewModelScope.launch {
            runCatching { repository.renameGroup(group, null) }
                .onFailure { _errors.send(it.message ?: "移除分组失败") }
        }
    }

    /** 导入 JSON 文本；数组与单条对象都支持。 */
    fun import(text: String) {
        viewModelScope.launch {
            val parsed = ReplaceRuleJson.parse(text)
            if (parsed.isEmpty()) {
                _errors.send("没有识别到替换规则")
                return@launch
            }
            runCatching { repository.import(parsed) }
                .onSuccess { _errors.send("已导入 ${parsed.size} 条规则") }
                .onFailure { _errors.send(it.message ?: "导入失败") }
        }
    }

    private val _exported = Channel<String>(Channel.BUFFERED)
    val exported = _exported.receiveAsFlow()

    fun export() {
        viewModelScope.launch {
            val all = runCatching { repository.exportAll() }.getOrElse { emptyList() }
            if (all.isEmpty()) {
                _errors.send("还没有替换规则")
                return@launch
            }
            _exported.send(ReplaceRuleJson.encode(all))
        }
    }

    fun delete(id: Long) {
        viewModelScope.launch {
            runCatching { repository.delete(id) }
                .onFailure { _errors.send(it.message ?: "删除失败") }
        }
    }

    private companion object {
        const val FIVE_SECONDS = 5_000L
    }
}
