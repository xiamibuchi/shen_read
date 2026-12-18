package io.shenread.core.common.di

import javax.inject.Qualifier

/**
 * 调度器全部走注入，禁止在业务代码里硬编码 `Dispatchers.IO`。
 *
 * 理由（对齐 kotlin.md 审查清单）：硬编码的 Dispatcher 无法在单元测试里
 * 替换成 `StandardTestDispatcher`，导致 Flow 测试只能用 `runBlocking` + sleep。
 */
@Qualifier
@Retention(AnnotationRetention.RUNTIME)
annotation class IoDispatcher

@Qualifier
@Retention(AnnotationRetention.RUNTIME)
annotation class DefaultDispatcher

@Qualifier
@Retention(AnnotationRetention.RUNTIME)
annotation class ApplicationScope
