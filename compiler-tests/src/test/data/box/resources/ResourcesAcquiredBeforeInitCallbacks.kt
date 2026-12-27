// ENABLE_SUSPEND_PROVIDERS
// RESOURCE_TYPES: Resource
// WITH_COROUTINES

class Scope(val events: MutableList<String>)

typealias Resource<T> = suspend Scope.() -> T

class Connection

@DependencyGraph(AppScope::class)
interface AppGraph : CloseableGraph {
  val connection: Connection

  // A synchronous callback still runs after every resource is acquired.
  @OnGraphInit
  fun start(scope: Scope, connection: Connection) {
    scope.events += "start"
  }

  @Provides
  @SingleIn(AppScope::class)
  fun connection(): Resource<Connection> = {
    events += "acquire connection"
    Connection()
  }

  @DependencyGraph.Factory
  fun interface Factory {
    suspend fun create(@Provides scope: Scope): AppGraph
  }
}

fun box(): String {
  val events = mutableListOf<String>()
  runBlocking { createGraphFactory<AppGraph.Factory>().create(Scope(events)) }
  assertEquals(listOf("acquire connection", "start"), events)
  return "OK"
}
