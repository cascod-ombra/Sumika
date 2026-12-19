package io.github.cascodombra.sumika.sourceapi.internal

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.JsonObject
import rx.Observable
import rx.Subscriber
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** JsonObject vuoto, valore iniziale di `memo` in SManga e SChapter. */
val JsonObject.Companion.EMPTY: JsonObject get() = EmptyJson

private val EmptyJson = JsonObject(emptyMap())

/**
 * Attende l'unico valore di un Observable di RxJava 1, per le estensioni scritte con la vecchia API.
 * Annullare la coroutine annulla anche la sottoscrizione.
 */
suspend fun <T> Observable<T>.awaitSingle(): T = suspendCancellableCoroutine { cont ->
    val subscription = single().subscribe(
        object : Subscriber<T>() {
            override fun onStart() = request(1)

            override fun onNext(value: T) {
                if (cont.isActive) cont.resume(value)
            }

            override fun onCompleted() {
                if (cont.isActive) cont.resumeWithException(IllegalStateException("Observable completed without a value"))
            }

            override fun onError(e: Throwable) {
                if (cont.isActive) cont.resumeWithException(e)
            }
        },
    )
    cont.invokeOnCancellation { subscription.unsubscribe() }
}
