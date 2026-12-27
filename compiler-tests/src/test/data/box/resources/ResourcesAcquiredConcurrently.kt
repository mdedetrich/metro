// ENABLE_SUSPEND_PROVIDERS
// RESOURCE_TYPES: Resource
// RESOURCE_ACQUISITION_CONCURRENCY: 4
// IGNORE_BACKEND: JS_IR

// Resources with no dependency path between them are acquired at the same time. A resource that
// depends on others starts once they finish, and the scope releases it first.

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

class Server(val database: Database, val cache: Cache)

@DependencyGraph(AppScope::class)
interface AppGraph {
  val server: Server

  @Provides
  @SingleIn(AppScope::class)
  fun database(): Resource<Database> = {
    acquireTogether("database")
    Database()
  }

  @Provides
  @SingleIn(AppScope::class)
  fun cache(): Resource<Cache> = {
    acquireTogether("cache")
    Cache()
  }

  @Provides
  @SingleIn(AppScope::class)
  fun server(database: Database, cache: Cache): Resource<Server> = {
    events += "start server"
    onRelease { events += "release server" }
    Server(database, cache)
  }

  @DependencyGraph.Factory
  fun interface Factory {
    suspend fun create(@Provides scope: Scope): AppGraph
  }
}

fun box(): String {
  val scope = Scope()
  val graph = runBlocking { createGraphFactory<AppGraph.Factory>().create(scope) }
  check(graph.server.database === graph.server.database)

  val acquired = events.toList()
  assertEquals(setOf("start database", "start cache"), acquired.take(2).toSet())
  assertEquals(setOf("finish database", "finish cache"), acquired.subList(2, 4).toSet())
  assertEquals("start server", acquired[4])

  events.clear()
  scope.close()
  assertEquals("release server", events.first())
  assertEquals(setOf("release database", "release cache"), events.drop(1).toSet())
  return "OK"
}
