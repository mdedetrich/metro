// ENABLE_SUSPEND_PROVIDERS
// RESOURCE_TYPES: Resource, RequestResource
// WITH_COROUTINES

// An extension's own resource binding replaces the parent's binding of the same type, like any
// other binding the extension declares.

class Scope(val events: MutableList<String>)

class RequestScope(val events: MutableList<String>)

typealias Resource<T> = suspend Scope.() -> T

typealias RequestResource<T> = suspend RequestScope.() -> T

abstract class RequestMarker

class Connection(val owner: String)

@GraphExtension(RequestMarker::class)
interface RequestGraph {
  suspend fun connection(): Connection

  @Provides
  @SingleIn(RequestMarker::class)
  fun requestConnection(): RequestResource<Connection> = {
    events += "acquire request connection"
    Connection("request")
  }

  @GraphExtension.Factory
  fun interface Factory {
    fun create(@Provides scope: RequestScope): RequestGraph
  }
}

@DependencyGraph(AppScope::class)
interface AppGraph {
  suspend fun connection(): Connection

  val requestGraphFactory: RequestGraph.Factory

  @Provides
  @SingleIn(AppScope::class)
  fun appConnection(): Resource<Connection> = {
    events += "acquire app connection"
    Connection("app")
  }

  @DependencyGraph.Factory
  fun interface Factory {
    fun create(@Provides scope: Scope): AppGraph
  }
}

fun box(): String {
  val events = mutableListOf<String>()
  val graph = createGraphFactory<AppGraph.Factory>().create(Scope(events))
  val request = graph.requestGraphFactory.create(RequestScope(events))
  runBlocking {
    assertEquals("app", graph.connection().owner)
    assertEquals("request", request.connection().owner)
  }
  assertEquals(listOf("acquire app connection", "acquire request connection"), events)
  return "OK"
}
