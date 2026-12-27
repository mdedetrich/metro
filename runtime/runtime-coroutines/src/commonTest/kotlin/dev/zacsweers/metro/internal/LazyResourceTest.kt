// Copyright (C) 2026 Zac Sweers
// SPDX-License-Identifier: Apache-2.0
@file:OptIn(ExperimentalMetroCoroutinesApi::class)

package dev.zacsweers.metro.internal

import dev.zacsweers.metro.AllocatedResource
import dev.zacsweers.metro.ExperimentalMetroCoroutinesApi
import dev.zacsweers.metro.ResourceAdapter
import dev.zacsweers.metro.SuspendProvider
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class LazyResourceTest {
  /** A scope that records releases and runs them in reverse order, like Arrow's ResourceScope. */
  private class Scope(val events: MutableList<String>) {
    val releases = mutableListOf<suspend (Throwable?) -> Unit>()

    fun install(name: String) {
      events += "acquire $name"
      releases += { events += "release $name" }
    }

    suspend fun close(failure: Throwable? = null) {
      val pending = releases.asReversed().toList()
      releases.clear()
      for (release in pending) {
        release(failure)
      }
    }
  }

  private class Adapter(private val events: MutableList<String>) : ResourceAdapter<Scope> {
    override suspend fun <T> allocate(resource: suspend Scope.() -> T): AllocatedResource<T> {
      val scope = Scope(events)
      return AllocatedResource(scope.resource()) { failure -> scope.close(failure) }
    }

    override suspend fun onRelease(scope: Scope, release: suspend (failure: Throwable?) -> Unit) {
      scope.releases += release
    }
  }

  private fun lazyResource(
    name: String,
    registry: LazyResourceRegistry<Scope>,
    acquire: suspend Scope.() -> String = {
      install(name)
      name
    },
  ): LazyResource<Scope, String> =
    LazyResource(name, SuspendProvider { acquire }).also { it.attach(registry) }

  @Test
  fun `acquires once and caches the value`() = runTest {
    val events = mutableListOf<String>()
    val registry = LazyResourceRegistry(Adapter(events))
    val resource = lazyResource("client", registry)

    assertEquals("client", resource.await())
    assertEquals("client", resource.await())
    assertEquals(listOf("acquire client"), events)
  }

  @Test
  fun `releases in reverse acquisition order when the scope closes`() = runTest {
    val events = mutableListOf<String>()
    val scope = Scope(events)
    val registry = LazyResourceRegistry(Adapter(events))
    registry.registerWith(scope)
    val first = lazyResource("first", registry)
    val second = lazyResource("second", registry)

    second.await()
    first.await()
    scope.close()

    assertEquals(
      listOf("acquire second", "acquire first", "release first", "release second"),
      events,
    )
  }

  @Test
  fun `a request after close fails without acquiring`() = runTest {
    val events = mutableListOf<String>()
    val registry = LazyResourceRegistry(Adapter(events))
    val resource = lazyResource("client", registry)
    registry.close(null)

    val failure = assertFailsWith<IllegalStateException> { resource.await() }
    assertTrue(failure.message!!.contains("after its graph started releasing"))
    assertEquals(emptyList(), events)
  }

  @Test
  fun `a request before the registry is attached fails`() = runTest {
    val resource = LazyResource<Scope, String>("client", SuspendProvider { { "client" } })

    val failure = assertFailsWith<IllegalStateException> { resource.await() }
    assertTrue(failure.message!!.contains("still acquiring resources"))
  }

  @Test
  fun `close waits for a running acquisition and then releases it`() = runTest {
    val events = mutableListOf<String>()
    val registry = LazyResourceRegistry(Adapter(events))
    val acquiring = CompletableDeferred<Unit>()
    val finish = CompletableDeferred<Unit>()
    val resource =
      lazyResource("slow", registry) {
        acquiring.complete(Unit)
        finish.await()
        install("slow")
        "slow"
      }

    val request = async { resource.await() }
    acquiring.await()
    val close = launch { registry.close(null) }
    runCurrent()
    assertEquals(emptyList(), events)

    finish.complete(Unit)
    assertEquals("slow", request.await())
    close.join()
    assertEquals(listOf("acquire slow", "release slow"), events)
  }

  @Test
  fun `a failed release doesn't stop the others`() = runTest {
    val events = mutableListOf<String>()
    val registry = LazyResourceRegistry(Adapter(events))
    val broken = IllegalStateException("broken")
    val first = lazyResource("first", registry)
    val failing =
      lazyResource("failing", registry) {
        releases += { throw broken }
        "failing"
      }
    val last = lazyResource("last", registry)

    first.await()
    failing.await()
    last.await()

    val failure = assertFailsWith<IllegalStateException> { registry.close(null) }
    assertSame(broken, failure)
    assertEquals(listOf("acquire first", "acquire last", "release last", "release first"), events)
  }

  @Test
  fun `a failed acquisition isn't cached`() = runTest {
    val events = mutableListOf<String>()
    val registry = LazyResourceRegistry(Adapter(events))
    var attempts = 0
    val resource =
      lazyResource("flaky", registry) {
        attempts++
        check(attempts > 1) { "first attempt fails" }
        install("flaky")
        "flaky"
      }

    assertFailsWith<IllegalStateException> { resource.await() }
    assertEquals("flaky", resource.await())
    assertEquals(2, attempts)
  }
}
