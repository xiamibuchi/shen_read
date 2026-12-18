package io.shenread.feature.source

import zxingcpp.BarcodeReader

/** 每处并发调用各自持有一个实例；相机、相册和宿主图片识别共用同一组选项。 */
internal fun newQrReader(): BarcodeReader = BarcodeReader().apply {
    options.formats = setOf(BarcodeReader.Format.QR_CODE)
    options.tryHarder = true
    options.tryRotate = true
    options.tryInvert = true
    options.maxNumberOfSymbols = MAX_QR_RESULTS
}

internal const val MAX_QR_RESULTS = 8
