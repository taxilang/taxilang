package lang.taxilang.jvm.core

import org.reactivestreams.Publisher
import org.reactivestreams.Subscriber
import org.reactivestreams.Subscription
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * A [Publisher] for a streaming query's results, which transports use instead of
 * `SubmissionPublisher`.
 *
 * Each subscriber gets its own stream: [start] runs when a subscriber subscribes, not before,
 * so no result is sent before anyone is listening. Results are delivered in the order
 * [start] sends them, and the stream ends - completed or failed - only after every result
 * before that has been delivered. (`SubmissionPublisher.closeExceptionally` signals the error
 * straight away, dropping results that haven't been delivered yet.)
 *
 * Results wait in a buffer until the subscriber requests them.
 */
class StreamPublisher<T>(private val start: (StreamSink<T>) -> Unit) : Publisher<T> {
   override fun subscribe(subscriber: Subscriber<in T>) {
      val subscription = BufferedSubscription(subscriber)
      subscriber.onSubscribe(subscription)
      try {
         start(subscription)
      } catch (e: Exception) {
         subscription.error(e)
      }
   }
}

/** Where a transport sends a stream's results, and how it ends the stream */
interface StreamSink<T> {
   fun next(item: T)
   fun complete()
   fun error(e: Throwable)

   /** True once the subscriber has cancelled - the transport can stop reading the response */
   val isCancelled: Boolean
}

private class BufferedSubscription<T>(private val subscriber: Subscriber<in T>) : Subscription, StreamSink<T> {
   private val buffer = ConcurrentLinkedQueue<T>()
   private val requested = AtomicLong()

   // Counts calls to drain() that happened while another was running, so only one
   // thread delivers to the subscriber at a time, and none is missed.
   private val pendingDrains = AtomicInteger()

   @Volatile
   private var failure: Throwable? = null

   // Set after failure, so a drain that sees finished also sees the failure
   @Volatile
   private var finished = false

   @Volatile
   override var isCancelled = false
      private set

   // Only read and written while draining
   private var ended = false

   override fun request(n: Long) {
      if (n <= 0) {
         buffer.clear()
         error(IllegalArgumentException("A subscriber must request a positive number of results, but requested $n"))
         return
      }
      requested.getAndUpdate { current -> if (Long.MAX_VALUE - current < n) Long.MAX_VALUE else current + n }
      drain()
   }

   override fun cancel() {
      isCancelled = true
      buffer.clear()
   }

   override fun next(item: T) {
      if (finished || isCancelled) return
      buffer.offer(item)
      drain()
   }

   override fun complete() {
      finished = true
      drain()
   }

   override fun error(e: Throwable) {
      if (finished) return
      failure = e
      finished = true
      drain()
   }

   private fun drain() {
      if (pendingDrains.getAndIncrement() != 0) return
      var missed = 1
      while (true) {
         while (!isCancelled && !ended) {
            if (requested.get() > 0) {
               val item = buffer.poll()
               if (item != null) {
                  if (requested.get() != Long.MAX_VALUE) requested.decrementAndGet()
                  subscriber.onNext(item)
                  continue
               }
            }
            if (finished && buffer.isEmpty()) {
               ended = true
               val failure = this.failure
               if (failure != null) subscriber.onError(failure) else subscriber.onComplete()
            }
            break
         }
         missed = pendingDrains.addAndGet(-missed)
         if (missed == 0) return
      }
   }
}
