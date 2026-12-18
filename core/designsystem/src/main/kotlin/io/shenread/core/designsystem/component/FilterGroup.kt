package io.shenread.core.designsystem.component

data class FilterGroup(val title: String, val options: List<String>, val selected: Int, val onSelect: (Int) -> Unit)
