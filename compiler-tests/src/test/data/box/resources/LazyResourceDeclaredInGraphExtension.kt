// ENABLE_SUSPEND_PROVIDERS
// RESOURCE_TYPES: Resource
// RESOURCE_ADAPTERS: Resource=FakeAdapter
// WITH_COROUTINES

// An extension's own lazy resource is acquired on first use. The extension provides its own scope,
// so the lazy resource is released with that scope, before the extension's eager resources.

// A minimal stand-in for Arrow's ResourceScope. Releases run in reverse registration order.
class Scope {
  private val releases = mutableListOf<suspend (Throwable?) -> Unit>()

  fun onRelease(release: suspend (Throwable?) -> Unit) {
    releases += release
  }

  suspend fun close(failure: Throwable? = null) {
    val pending = releases.asReversed().toList()
    releases.clear()
    for (release in pending) {
      release(failure)
    }
  }
}

typealias Resource<T> = suspend Scope.() -> T

val events = mutableListOf<String>()

// Acquires a resource in its own scope, like Arrow's allocate, and releases that scope on failure.
object FakeAdapter : ResourceAdapter<Scope> {
  override suspend fun <T> allocate(resource: suspend Scope.() -> T): AllocatedResource<T> {
    val scope = Scope()
    val value =
      try {
        scope.resource()
      } catch (failure: Throwable) {
        scope.close(failure)
        throw failure
      }
    return AllocatedResource(value) { failure -> scope.close(failure) }
  }

  override suspend fun onRelease(scope: Scope, release: suspend (failure: Throwable?) -> Unit) {
    scope.onRelease(release)
  }
}

class Session

class Audit(val session: Session)

abstract class RequestMarker

@GraphExtension(RequestMarker::class)
interface RequestGraph {
  val session: Session
  val audit: SuspendLazy<Audit>

  @Provides
  @SingleIn(RequestMarker::class)
  fun session(): Resource<Session> = {
    events += "acquire session"
    onRelease { events += "release session" }
    Session()
  }

  @Provides
  @SingleIn(RequestMarker::class)
  fun audit(session: Session): Resource<Audit> = {
    events += "acquire audit"
    onRelease { events += "release audit" }
    Audit(session)
  }

  @GraphExtension.Factory
  fun interface Factory {
    suspend fun create(@Provides scope: Scope): RequestGraph
  }
}

@DependencyGraph(AppScope::class)
interface AppGraph {
  val requestGraphFactory: RequestGraph.Factory

  @DependencyGraph.Factory
  fun interface Factory {
    suspend fun create(@Provides scope: Scope): AppGraph
  }
}

fun box(): String {
  val appScope = Scope()
  val graph = runBlocking { createGraphFactory<AppGraph.Factory>().create(appScope) }
  val requestScope = Scope()
  val request = runBlocking { graph.requestGraphFactory.create(requestScope) }
  assertEquals(listOf("acquire session"), events)

  val first = runBlocking { request.audit.await() }
  val second = runBlocking { request.audit.await() }
  check(first === second)
  check(first.session === request.session)

  runBlocking { requestScope.close() }
  assertEquals(
    listOf("acquire session", "acquire audit", "release audit", "release session"),
    events,
  )
  // The audit was released with the request, so the app's scope has nothing more to release.
  runBlocking { appScope.close() }
  assertEquals(4, events.size)
  return "OK"
}
