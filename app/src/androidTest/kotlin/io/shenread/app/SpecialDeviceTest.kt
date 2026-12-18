package io.shenread.app

/** 性能、实验或依赖外部准备的设备专项，不属于默认设备回归。 */
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class SpecialDeviceTest
