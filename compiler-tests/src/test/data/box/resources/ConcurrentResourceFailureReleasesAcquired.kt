// ENABLE_SUSPEND_PROVIDERS
// RESOURCE_TYPES: Resource
// IGNORE_BACKEND: JS_IR

// A failure while acquiring dependencies concurrently fails the request. The scope still holds the
// releases of the resources that were acquired, and the dependent never starts.

import java.util.Collections
import kotlinx.coroutines.runBlocking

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

class Database

class Cache

class Server(val database: Database, val cache: Cache)

@DependencyGraph(AppScope::class)
interface AppGraph {
  suspend fun server(): Server

  @Provides
  @SingleIn(AppScope::class)
  fun provideDatabase(): Resource<Database> = {
    events += "acquire database"
    error("database failed")
  }

  @Provides
  @SingleIn(AppScope::class)
  fun provideCache(): Resource<Cache> = {
    events += "acquire cache"
    onRelease { events += "release cache" }
    Cache()
  }

  @Provides
  @SingleIn(AppScope::class)
  fun provideServer(database: Database, cache: Cache): Resource<Server> = {
    events += "acquire server"
    Server(database, cache)
  }

  @DependencyGraph.Factory
  fun interface Factory {
    fun create(@Provides scope: Scope): AppGraph
  }
}

fun box(): String {
  val scope = Scope()
  val graph = createGraphFactory<AppGraph.Factory>().create(scope)
  val failure = runCatching { runBlocking { graph.server() } }
  assertEquals("database failed", failure.exceptionOrNull()?.message)
  check("acquire server" !in events)

  // The cache may or may not have been acquired before the failure cancelled it.
  val cacheAcquired = "acquire cache" in events
  events.clear()
  scope.close()
  assertEquals(if (cacheAcquired) listOf("release cache") else emptyList(), events.toList())
  return "OK"
}
