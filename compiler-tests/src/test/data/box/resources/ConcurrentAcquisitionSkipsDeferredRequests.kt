// ENABLE_SUSPEND_PROVIDERS
// RESOURCE_TYPES: Resource
// IGNORE_BACKEND: JS_IR

// Concurrent acquisition only follows plain requests. A resource requested through SuspendLazy
// stays unacquired until it's awaited.

import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class Scope {
  private val releases = Collections.synchronizedList(mutableListOf<() -> Unit>())

  fun onRelease(release: () -> Unit) {
    releases += release
  }

  fun close() {
    releases.toList().asReversed().forEach { it() }
  }
}

typealias Resource<T> = suspend Scope.() -> T

val events: MutableList<String> = Collections.synchronizedList(mutableListOf())

val started = AtomicInteger()
val bothStarted = CompletableDeferred<Unit>()

// Each one finishes only once both have started, so sequential acquisition would time out.
suspend fun Scope.acquireTogether(name: String) {
  events += "start $name"
  if (started.incrementAndGet() == 2) {
    bothStarted.complete(Unit)
  }
  withTimeout(10_000) { bothStarted.await() }
  events += "finish $name"
  onRelease { events += "release $name" }
}

class Database

class Cache

class Reports

class Server(val database: Database, val cache: Cache, val reports: SuspendLazy<Reports>)

@DependencyGraph(AppScope::class)
interface AppGraph {
  suspend fun server(): Server

  @Provides
  @SingleIn(AppScope::class)
  fun provideDatabase(): Resource<Database> = {
    acquireTogether("database")
    Database()
  }

  @Provides
  @SingleIn(AppScope::class)
  fun provideCache(): Resource<Cache> = {
    acquireTogether("cache")
    Cache()
  }

  @Provides
  @SingleIn(AppScope::class)
  fun provideReports(): Resource<Reports> = {
    events += "acquire reports"
    Reports()
  }

  @Provides
  @SingleIn(AppScope::class)
  fun provideServer(
    database: Database,
    cache: Cache,
    reports: SuspendLazy<Reports>,
  ): Resource<Server> = { Server(database, cache, reports) }

  @DependencyGraph.Factory
  fun interface Factory {
    fun create(@Provides scope: Scope): AppGraph
  }
}

fun box(): String {
  val graph = createGraphFactory<AppGraph.Factory>().create(Scope())
  val server = runBlocking { graph.server() }
  check("acquire reports" !in events)

  runBlocking { server.reports.await() }
  assertEquals("acquire reports", events.last())
  return "OK"
}
