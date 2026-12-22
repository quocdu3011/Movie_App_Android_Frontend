package com.example.movieapp.data.repository

import com.example.movieapp.core.common.Result
import com.example.movieapp.core.network.model.ApiResponseDto
import kotlinx.serialization.json.Json
import retrofit2.HttpException
import retrofit2.Response
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException

suspend fun <T, R> safeApiCall(
    json: Json,
    apiCall: suspend () -> ApiResponseDto<T>,
    transform: (T) -> R
): Result<R> {
    return try {
        val response = apiCall()
        if (response.success) {
            @Suppress("UNCHECKED_CAST")
            Result.Success(transform(response.data as T))
        } else {
            val code = response.error?.code ?: "UNKNOWN_ERROR"
            val message = response.error?.message ?: "Unknown error occurred"
            Result.Error(code = code, message = message, requestId = response.requestId)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: HttpException) {
        httpError(json, e.code(), e.message(), e.response()?.errorBody()?.string(), e)
    } catch (e: Exception) {
        clientError(e)
    }
}

suspend fun safeVoidApiCall(
    json: Json,
    apiCall: suspend () -> Response<Unit>
): Result<Unit> {
    return try {
        val response = apiCall()
        if (response.isSuccessful) {
            Result.Success(Unit)
        } else {
            httpError(json, response.code(), response.message(), response.errorBody()?.string())
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        clientError(e)
    }
}

private fun httpError(
    json: Json,
    status: Int,
    message: String,
    body: String?,
    throwable: Throwable? = null
): Result.Error {
    val parsed = try {
        body?.let { json.decodeFromString<ApiResponseDto<Unit>>(it) }
    } catch (_: Exception) {
        null
    }
    return Result.Error(
        code = parsed?.error?.code ?: "HTTP_$status",
        message = parsed?.error?.message ?: message,
        requestId = parsed?.requestId,
        throwable = throwable,
        httpStatus = status
    )
}

private fun clientError(e: Exception): Result.Error {
    val message = if (e is IOException) {
        "Không thể kết nối đến máy chủ. Vui lòng kiểm tra lại mạng."
    } else {
        e.localizedMessage ?: "Đã xảy ra lỗi"
    }
    return Result.Error(code = "CLIENT_ERROR", message = message, throwable = e)
}
