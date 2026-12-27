// ENABLE_SUSPEND_PROVIDERS
// RESOURCE_TYPES: Resource
// WITH_COROUTINES

// An extension that provides its own binding of the scope type binds its resources into that scope.
// The parent's resources stay in the parent's scope.

class Scope(val name: String, val events: MutableList<String>) {
  private val releases = mutableListOf<() -> Unit>()

  fun onRelease(release: () -> Unit) {
    releases += release
  }

  fun close() {
    releases.asReversed().forEach { it() }
  }
}

typealias Resource<T> = suspend Scope.() -> T

abstract class RequestMarker

class Connection

class Session(val connection: Connection)

@GraphExtension(RequestMarker::class)
interface RequestGraph {
  val session: Session

  @Provides
  @SingleIn(RequestMarker::class)
  fun session(connection: Connection): Resource<Session> = {
    events += "acquire session in $name"
    onRelease { events += "release session" }
    Session(connection)
  }

  @GraphExtension.Factory
  fun interface Factory {
    suspend fun create(@Provides scope: Scope): RequestGraph
  }
}

@DependencyGraph(AppScope::class)
interface AppGraph {
  val connection: Connection
  val requestGraphFactory: RequestGraph.Factory

  @Provides
  @SingleIn(AppScope::class)
  fun connection(): Resource<Connection> = {
    events += "acquire connection in $name"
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
  val request = runBlocking { graph.requestGraphFactory.create(requestScope) }
  check(request.session.connection === graph.connection)

  requestScope.close()
  assertEquals(
    listOf("acquire connection in app", "acquire session in request", "release session"),
    events,
  )
  appScope.close()
  assertEquals("release connection", events.last())
  return "OK"
}
