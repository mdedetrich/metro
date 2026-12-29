// ENABLE_SUSPEND_PROVIDERS
// RESOURCE_TYPES: Resource
// IGNORE_BACKEND: JS_IR

// Concurrent acquisition follows plain requests through other bindings. Two resources that depend
// on the same resource share one acquisition of it.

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

class Config

class Database(val config: Config)

class Cache(val config: Config)

// Not a resource. The server reaches the database through it.
@Inject class Repository(val database: Database)

class Server(val repository: Repository, val cache: Cache)

@DependencyGraph(AppScope::class)
interface AppGraph {
  suspend fun server(): Server

  @Provides
  @SingleIn(AppScope::class)
  fun provideConfig(): Resource<Config> = {
    events += "acquire config"
    Config()
  }

  @Provides
  @SingleIn(AppScope::class)
  fun provideDatabase(config: Config): Resource<Database> = {
    acquireTogether("database")
    Database(config)
  }

  @Provides
  @SingleIn(AppScope::class)
  fun provideCache(config: Config): Resource<Cache> = {
    acquireTogether("cache")
    Cache(config)
  }

  @Provides
  @SingleIn(AppScope::class)
  fun provideServer(repository: Repository, cache: Cache): Resource<Server> = {
    Server(repository, cache)
  }

  @DependencyGraph.Factory
  fun interface Factory {
    fun create(@Provides scope: Scope): AppGraph
  }
}

fun box(): String {
  val graph = createGraphFactory<AppGraph.Factory>().create(Scope())
  val server = runBlocking { graph.server() }
  check(server.repository.database.config === server.cache.config)
  assertEquals(1, events.count { it == "acquire config" })
  return "OK"
}
