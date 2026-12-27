// ENABLE_SUSPEND_PROVIDERS
// RESOURCE_TYPES: Resource
// RESOURCE_ADAPTERS: Resource=FakeAdapter
// WITH_COROUTINES

// One plain request makes a resource eager, even if other requests defer it.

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

@Inject class ReportJob(val client: ReportClient)

@DependencyGraph(AppScope::class)
interface AppGraph {
  val reportClient: SuspendLazy<ReportClient>
  val job: ReportJob

  @Provides
  @SingleIn(AppScope::class)
  fun reportClient(): Resource<ReportClient> = {
    events += "acquire report client"
    ReportClient()
  }

  @DependencyGraph.Factory
  fun interface Factory {
    suspend fun create(@Provides scope: Scope): AppGraph
  }
}

fun box(): String {
  val graph = runBlocking { createGraphFactory<AppGraph.Factory>().create(Scope()) }
  assertEquals(listOf("acquire report client"), events)
  check(runBlocking { graph.reportClient.await() } === graph.job.client)
  assertEquals(listOf("acquire report client"), events)
  return "OK"
}
