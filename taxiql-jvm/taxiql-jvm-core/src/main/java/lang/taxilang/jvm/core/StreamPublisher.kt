package lang.taxilang.jvm.core

import org.reactivestreams.FlowAdapters
import org.reactivestreams.Publisher
import org.reactivestreams.Subscriber
import org.reactivestreams.Subscription
import java.util.concurrent.SubmissionPublisher
import java.util.concurrent.atomic.AtomicReference

/**
 * Where a transport sends the results of a streaming response, one at a time.
 *
 * Call [submit] for each result, then exactly one of [complete] or [fail].
 */
class StreamSink<T> internal constructor(
   private val publisher: SubmissionPublisher<T>,
   private val error: AtomicReference<Throwable?>,
) {
   fun submit(item: T) {
      publisher.submit(item)
   }

   fun complete() = publisher.close()

   /**
    * Ends the stream with [error]. The subscriber still receives every item
    * submitted before this call, then gets the error.
    */
   fun fail(error: Throwable) {
      this.error.compareAndSet(null, error)
      publisher.close()
   }
}

/**
 * Creates a [Publisher] for a streaming response.
 *
 * [produce] runs once per subscriber, after that subscriber is attached, so no
 * result is sent before anyone is listening. It should start the request and
 * return; results are then sent to the [StreamSink] from any thread.
 *
 * Use this rather than [SubmissionPublisher.closeExceptionally], which drops
 * results that were submitted but not yet delivered.
 */
fun <T> streamPublisher(produce: (StreamSink<T>) -> Unit): Publisher<T> = Publisher { subscriber ->
   val publisher = SubmissionPublisher<T>()
   val error = AtomicReference<Throwable?>()
   publisher.subscribe(FlowAdapters.toFlowSubscriber(ErrorAfterItemsSubscriber(subscriber, error)))
   produce(StreamSink(publisher, error))
}

/** Passes everything through, but turns completion into an error when the stream failed. */
private class ErrorAfterItemsSubscriber<T>(
   private val downstream: Subscriber<in T>,
   private val error: AtomicReference<Throwable?>,
) : Subscriber<T> {
   override fun onSubscribe(s: Subscription) = downstream.onSubscribe(s)
   override fun onNext(item: T) = downstream.onNext(item)
   override fun onError(t: Throwable) = downstream.onError(t)
   override fun onComplete() {
      val failure = error.get()
      if (failure == null) downstream.onComplete() else downstream.onError(failure)
   }
}
