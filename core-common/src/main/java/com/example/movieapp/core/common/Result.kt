package com.example.movieapp.core.common

import java.io.IOException

sealed interface Result<out T> {
    data class Success<out T>(val data: T) : Result<T>
    data class Error(
        val code: String,
        val message: String,
        val requestId: String? = null,
        val throwable: Throwable? = null,
        val httpStatus: Int? = null
    ) : Result<Nothing> {
        /** Lỗi tạm thời (mất mạng, server quá tải): thử lại được, không phải bị server từ chối. */
        val isTransient: Boolean
            get() = throwable is IOException || httpStatus == 429 || (httpStatus ?: 0) >= 500
    }
}

inline fun <T> Result<T>.getOrNull(): T? = when (this) {
    is Result.Success -> data
    is Result.Error -> null
}

inline fun <T> Result<T>.getOrDefault(defaultValue: @UnsafeVariance T): T = when (this) {
    is Result.Success -> data
    is Result.Error -> defaultValue
}

inline fun <T, R> Result<T>.map(transform: (T) -> R): Result<R> = when (this) {
    is Result.Success -> Result.Success(transform(data))
    is Result.Error -> this
}

inline fun <T> Result<T>.onSuccess(action: (T) -> Unit): Result<T> {
    if (this is Result.Success) action(data)
    return this
}

inline fun <T> Result<T>.onError(action: (Result.Error) -> Unit): Result<T> {
    if (this is Result.Error) action(this)
    return this
}
