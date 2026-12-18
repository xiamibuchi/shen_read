package io.shenread.core.contracts.source

class SourceHttpException(val statusCode: Int, message: String) : IllegalStateException(message)
