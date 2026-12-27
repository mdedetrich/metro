// ENABLE_SUSPEND_PROVIDERS
// RESOURCE_TYPES: Resource
// RESOURCE_ADAPTERS: Resource=FakeAdapter
// WITH_COROUTINES

// A failed acquisition isn't cached. The adapter releases what the failed attempt acquired, and the
// next request acquires again.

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

var attempts = 0

@DependencyGraph(AppScope::class)
interface AppGraph {
  val reportClient: SuspendLazy<ReportClient>

  @Provides
  @SingleIn(AppScope::class)
  fun reportClient(): Resource<ReportClient> = {
    attempts++
    val attempt = attempts
    events += "acquire part $attempt"
    onRelease { events += "release part $attempt" }
    if (attempt == 1) {
      error("first attempt fails")
    }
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
  val failure = assertFailsWith<IllegalStateException> { runBlocking { graph.reportClient.await() } }
  assertEquals("first attempt fails", failure.message)
  assertFalse(graph.reportClient.isInitialized())

  runBlocking { graph.reportClient.await() }
  runBlocking { scope.close() }
  assertEquals(listOf("acquire part 1", "release part 1", "acquire part 2", "release part 2"), events)
  return "OK"
}
