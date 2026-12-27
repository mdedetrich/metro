// ENABLE_SUSPEND_PROVIDERS
// RESOURCE_TYPES: RequestResource
// WITH_COROUTINES

// A child graph inherits its parent's unscoped providers. Its own resource binding of the same
// type replaces the inherited provider.

class RequestScope

typealias RequestResource<T> = suspend RequestScope.() -> T

abstract class RequestMarker

class Connection(val owner: String)

@GraphExtension(RequestMarker::class)
interface RequestGraph {
  suspend fun connection(): Connection

  @Provides
  @SingleIn(RequestMarker::class)
  fun requestConnection(): RequestResource<Connection> = { Connection("request") }

  @GraphExtension.Factory
  fun interface Factory {
    fun create(@Provides scope: RequestScope): RequestGraph
  }
}

@DependencyGraph(AppScope::class)
interface AppGraph {
  val connection: Connection

  val requestGraphFactory: RequestGraph.Factory

  @Provides fun appConnection(): Connection = Connection("app")
}

fun box(): String {
  val graph = createGraph<AppGraph>()
  val request = graph.requestGraphFactory.create(RequestScope())
  assertEquals("app", graph.connection.owner)
  assertEquals("request", runBlocking { request.connection() }.owner)
  return "OK"
}
