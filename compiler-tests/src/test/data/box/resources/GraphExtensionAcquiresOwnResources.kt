// ENABLE_SUSPEND_PROVIDERS
// RESOURCE_TYPES: Resource, RequestResource
// WITH_COROUTINES

// An extension acquires its own resources with its own scope type, on first request. They can
// depend on the parent's resources, which the parent acquires into its own scope.

class Scope(val name: String, val events: MutableList<String>) {
  private val releases = mutableListOf<() -> Unit>()

  fun onRelease(release: () -> Unit) {
    releases += release
  }

  fun close() {
    releases.asReversed().forEach { it() }
  }
}

class RequestScope(val scope: Scope)

typealias Resource<T> = suspend Scope.() -> T

typealias RequestResource<T> = suspend RequestScope.() -> T

abstract class RequestMarker

class Connection

class Session(val connection: Connection)

@GraphExtension(RequestMarker::class)
interface RequestGraph {
  suspend fun session(): Session

  @Provides
  @SingleIn(RequestMarker::class)
  fun session(connection: Connection): RequestResource<Session> = {
    scope.events += "acquire session"
    scope.onRelease { scope.events += "release session" }
    Session(connection)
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
  fun provideConnection(): Resource<Connection> = {
    events += "acquire connection"
    onRelease { events += "release connection" }
    Connection()
  }

  @DependencyGraph.Factory
  fun interface Factory {
    fun create(@Provides scope: Scope): AppGraph
  }
}

fun box(): String {
  val events = mutableListOf<String>()
  val appScope = Scope("app", events)
  val graph = createGraphFactory<AppGraph.Factory>().create(appScope)

  val requestScope = Scope("request", events)
  val request = graph.requestGraphFactory.create(RequestScope(requestScope))
  runBlocking { check(request.session().connection === graph.connection()) }

  requestScope.close()
  appScope.close()
  assertEquals(
    listOf("acquire connection", "acquire session", "release session", "release connection"),
    events,
  )
  return "OK"
}
