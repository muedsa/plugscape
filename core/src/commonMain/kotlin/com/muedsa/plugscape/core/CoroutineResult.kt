package com.muedsa.plugscape.core

import kotlinx.coroutines.CancellationException

/** 将执行失败包装为 [Result]，协程取消原样抛出。 */
suspend inline fun <T> runCatchingCancellable(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (error: Throwable) {
    Result.failure(error)
}
