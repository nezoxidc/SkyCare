package ru.skycare.app.data.api

import kotlinx.serialization.json.Json
import retrofit2.HttpException
import java.io.IOException

/**
 * Ошибка бэкенда в виде, пригодном для показа на экране.
 */
class ApiException(
    val status: Int,
    val error: ApiErrorDto,
) : RuntimeException(error.message) {

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun of(status: Int, code: String, message: String) =
            ApiException(status, ApiErrorDto(code, message))

        /** Приводит любое исключение сетевого слоя к ApiException. */
        fun from(throwable: Throwable): ApiException = when (throwable) {
            is ApiException -> throwable
            is HttpException -> {
                val body = runCatching { throwable.response()?.errorBody()?.string() }.getOrNull()
                val parsed = body?.let {
                    runCatching { json.decodeFromString<ErrorEnvelope>(it).error }.getOrNull()
                }
                ApiException(
                    throwable.code(),
                    parsed ?: ApiErrorDto("HTTP_${throwable.code()}", "Бэкенд ответил ошибкой ${throwable.code()}")
                )
            }
            is IOException -> ApiException(
                0,
                ApiErrorDto("NETWORK_UNAVAILABLE", "Нет связи с сервером SkyCare. Проверьте подключение.")
            )
            else -> ApiException(
                0,
                ApiErrorDto("UNEXPECTED", "Не удалось прочитать ответ сервера. Попробуйте ещё раз.")
            )
        }
    }
}
