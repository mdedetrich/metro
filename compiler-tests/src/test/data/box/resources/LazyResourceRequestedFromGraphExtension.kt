// ENABLE_SUSPEND_PROVIDERS
// RESOURCE_TYPES: Resource
// RESOURCE_ADAPTERS: Resource=FakeAdapter
// WITH_COROUTINES

// A child graph's deferred request leaves the parent's resource lazy. A plain request from the
// parent's own bindings would make it eager.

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

class ReportClient

abstract class RequestMarker

@GraphExtension(RequestMarker::class)
interface RequestGraph {
  val reportClient: SuspendLazy<ReportClient>

  @GraphExtension.Factory
  fun interface Factory {
    fun create(): RequestGraph
  }
}

@DependencyGraph(AppScope::class)
interface AppGraph {
  val requestGraphFactory: RequestGraph.Factory

  @Provides
  @SingleIn(AppScope::class)
  fun reportClient(): Resource<ReportClient> = {
    events += "acquire report client"
    onRelease { events += "release report client" }
    ReportClient()
  }

  @DependencyGraph.Factory
  fun interface Factory {
    suspend fun create(@Provides scope: Scope): AppGraph
  }
}

fun box(): String {
  val scope = Scope()
  val graph = runBlocking { createGraphFactory<AppGraph.Factory>().create(scope) }
  assertEquals(emptyList(), events)

  val first = runBlocking { graph.requestGraphFactory.create().reportClient.await() }
  val second = runBlocking { graph.requestGraphFactory.create().reportClient.await() }
  check(first === second)
  runBlocking { scope.close() }
  assertEquals(listOf("acquire report client", "release report client"), events)
  return "OK"
}
