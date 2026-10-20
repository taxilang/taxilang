package lang.taxilang.jvm.core

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.reactivestreams.Subscriber
import org.reactivestreams.Subscription
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

private class RecordingSubscriber<T>(private val initialRequest: Long = Long.MAX_VALUE) : Subscriber<T> {
   val items = CopyOnWriteArrayList<T>()
   @Volatile var error: Throwable? = null
   @Volatile var completed = false
   val ended = CountDownLatch(1)
   lateinit var subscription: Subscription

   override fun onSubscribe(s: Subscription) {
      subscription = s
      if (initialRequest > 0) s.request(initialRequest)
   }

   override fun onNext(item: T) {
      items.add(item)
   }

   override fun onError(t: Throwable) {
      error = t
      ended.countDown()
   }

   override fun onComplete() {
      completed = true
      ended.countDown()
   }
}

class StreamPublisherTest : StringSpec({

   "starts producing only when subscribed, once per subscriber" {
      var starts = 0
      val publisher = StreamPublisher<String> { sink ->
         starts++
         sink.next("a")
         sink.complete()
      }
      starts shouldBe 0

      val first = RecordingSubscriber<String>()
      publisher.subscribe(first)
      val second = RecordingSubscriber<String>()
      publisher.subscribe(second)

      starts shouldBe 2
      first.items shouldBe listOf("a")
      second.items shouldBe listOf("a")
   }

   "delivers every result sent before an error, then the error" {
      // Results sent from another thread, immediately followed by the error: the case
      // SubmissionPublisher.closeExceptionally gets wrong
      repeat(500) {
         val publisher = StreamPublisher<Int> { sink ->
            Thread {
               (1..20).forEach { sink.next(it) }
               sink.error(IllegalStateException("failed"))
            }.start()
         }
         val subscriber = RecordingSubscriber<Int>()
         publisher.subscribe(subscriber)
         subscriber.ended.await(5, TimeUnit.SECONDS) shouldBe true

         subscriber.items shouldBe (1..20).toList()
         subscriber.error.shouldBeInstanceOf<IllegalStateException>()
      }
   }

   "delivers only what's requested, and ends after the rest is requested" {
      val publisher = StreamPublisher<String> { sink ->
         listOf("a", "b", "c").forEach { sink.next(it) }
         sink.complete()
      }
      val subscriber = RecordingSubscriber<String>(initialRequest = 2)
      publisher.subscribe(subscriber)

      subscriber.items shouldBe listOf("a", "b")
      subscriber.completed shouldBe false

      subscriber.subscription.request(1)
      subscriber.items shouldBe listOf("a", "b", "c")
      subscriber.completed shouldBe true
   }

   "stops delivering when cancelled, and tells the producer" {
      var sink: StreamSink<String>? = null
      val publisher = StreamPublisher<String> { sink = it }
      val subscriber = RecordingSubscriber<String>()
      publisher.subscribe(subscriber)

      sink!!.next("a")
      subscriber.subscription.cancel()
      sink!!.isCancelled shouldBe true
      sink!!.next("b")
      sink!!.complete()

      subscriber.items shouldBe listOf("a")
      subscriber.completed shouldBe false
   }

   "signals an error when a subscriber requests a non-positive number of results" {
      val publisher = StreamPublisher<String> { }
      val subscriber = RecordingSubscriber<String>(initialRequest = 0)
      publisher.subscribe(subscriber)
      subscriber.subscription.request(0)

      subscriber.error.shouldBeInstanceOf<IllegalArgumentException>()
   }

   "signals an error when the producer throws on start" {
      val publisher = StreamPublisher<String> { throw IllegalStateException("couldn't connect") }
      val subscriber = RecordingSubscriber<String>()
      publisher.subscribe(subscriber)

      subscriber.error.shouldBeInstanceOf<IllegalStateException>()
   }
})
