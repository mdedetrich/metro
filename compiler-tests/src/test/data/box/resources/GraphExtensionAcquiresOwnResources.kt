// ENABLE_SUSPEND_PROVIDERS
// RESOURCE_TYPES: Resource, RequestResource
// WITH_COROUTINES

// An extension acquires its own resources when it's created, with its own scope. Its resources can
// depend on the parent's resources, which the parent already acquired.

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
  val session: Session

  @Provides
  @SingleIn(RequestMarker::class)
  fun session(connection: Connection): RequestResource<Session> = {
    scope.events += "acquire session"
    scope.onRelease { scope.events += "release session" }
    Session(connection)
  }

  @GraphExtension.Factory
  fun interface Factory {
    suspend fun create(@Provides scope: RequestScope): RequestGraph
  }
}

@DependencyGraph(AppScope::class)
interface AppGraph {
  val connection: Connection
  val requestGraphFactory: RequestGraph.Factory

  @Provides
  @SingleIn(AppScope::class)
  fun connection(): Resource<Connection> = {
    events += "acquire connection"
    onRelease { events += "release connection" }
    Connection()
  }

  @DependencyGraph.Factory
  fun interface Factory {
    suspend fun create(@Provides scope: Scope): AppGraph
  }
}

fun box(): String {
  val events = mutableListOf<String>()
  val appScope = Scope("app", events)
  val graph = runBlocking { createGraphFactory<AppGraph.Factory>().create(appScope) }

  val requestScope = Scope("request", events)
  val request = runBlocking { graph.requestGraphFactory.create(RequestScope(requestScope)) }
  check(request.session.connection === graph.connection)

  requestScope.close()
  appScope.close()
  assertEquals(
    listOf("acquire connection", "acquire session", "release session", "release connection"),
    events,
  )
  return "OK"
}
