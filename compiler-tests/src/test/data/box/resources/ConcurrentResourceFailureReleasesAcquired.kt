// ENABLE_SUSPEND_PROVIDERS
// RESOURCE_TYPES: Resource
// RESOURCE_ACQUISITION_CONCURRENCY: 4
// IGNORE_BACKEND: JS_IR

// A failure during concurrent acquisition fails creation. The scope still holds the releases of the
// resources that were acquired, and the dependents of the failed resource never start.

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
  val server: Server

  @Provides
  @SingleIn(AppScope::class)
  fun database(): Resource<Database> = {
    events += "acquire database"
    onRelease { events += "release database" }
    Database()
  }

  @Provides
  @SingleIn(AppScope::class)
  fun cache(database: Database): Resource<Cache> = { error("cache is down") }

  @Provides
  @SingleIn(AppScope::class)
  fun server(database: Database, cache: Cache): Resource<Server> = {
    events += "acquire server"
    Server(database, cache)
  }

  @DependencyGraph.Factory
  fun interface Factory {
    suspend fun create(@Provides scope: Scope): AppGraph
  }
}

fun box(): String {
  val scope = Scope()
  val failure =
    assertFailsWith<IllegalStateException> {
      runBlocking { createGraphFactory<AppGraph.Factory>().create(scope) }
    }
  assertEquals("cache is down", failure.message)

  scope.close()
  assertEquals(listOf("acquire database", "release database"), events)
  return "OK"
}
