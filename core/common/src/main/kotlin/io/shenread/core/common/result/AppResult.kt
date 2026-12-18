package io.shenread.core.common.result

/**
 * 显式结果类型。
 *
 * 与 kotlin.md 的「网络请求结果使用密封类包装，不丢失错误信息」一致：
 * 不用 `Result<T>` 是为了避免业务层习惯性 `.getOrNull()` 把错误吞掉。
 */
sealed interface AppResult<out T> {
    data class Success<T>(val data: T) : AppResult<T>

    data class Failure(val error: AppError, val cause: Throwable? = null) : AppResult<Nothing>
}

sealed interface AppError {
    /** 网络不可达或超时，可重试。 */
    data object NetworkUnavailable : AppError

    /** 书源返回了内容但规则没解析出结果 —— 需要提示用户改书源。 */
    data class RuleMiss(val sourceUrl: String) : AppError

    /** 本地文件缺失（本地书被移动/删除）。 */
    data class LocalFileMissing(val path: String) : AppError

    /** 未预期的错误，仅用于兜底。 */
    data class Unexpected(val message: String?) : AppError
}

inline fun <T, R> AppResult<T>.map(transform: (T) -> R): AppResult<R> = when (this) {
    is AppResult.Success -> AppResult.Success(transform(data))
    is AppResult.Failure -> this
}
