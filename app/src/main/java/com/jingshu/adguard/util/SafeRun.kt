package com.jingshu.adguard.util

import kotlinx.coroutines.CancellationException

/** 捕获常规异常，但原样重抛 [CancellationException] 与 [Error]。 */
inline fun <T> runCatchingCancellable(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (e: CancellationException) {
    throw e
} catch (e: Error) {
    throw e
} catch (e: Throwable) {
    Result.failure(e)
}
