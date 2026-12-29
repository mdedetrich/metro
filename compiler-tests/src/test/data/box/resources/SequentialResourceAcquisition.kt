// ENABLE_SUSPEND_PROVIDERS
// RESOURCE_TYPES: Resource
// CONCURRENT_RESOURCE_ACQUISITION: false
// WITH_COROUTINES

// With concurrent acquisition disabled, a resource's dependencies are acquired one at a time in
// the order its provider declares them.

class Scope(val events: MutableList<String>)

typealias Resource<T> = suspend Scope.() -> T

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
    Database()
  }

  @Provides
  @SingleIn(AppScope::class)
  fun provideCache(): Resource<Cache> = {
    events += "acquire cache"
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
  val events = mutableListOf<String>()
  val graph = createGraphFactory<AppGraph.Factory>().create(Scope(events))
  runBlocking { graph.server() }
  assertEquals(listOf("acquire database", "acquire cache", "acquire server"), events)
  return "OK"
}
