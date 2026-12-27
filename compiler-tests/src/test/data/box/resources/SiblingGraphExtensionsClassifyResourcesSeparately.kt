// ENABLE_SUSPEND_PROVIDERS
// RESOURCE_TYPES: Resource
// RESOURCE_ADAPTERS: Resource=FakeAdapter
// WITH_COROUTINES

// Two sibling extensions share a contributed resource provider. Each graph decides on its own
// whether the resource is lazy, from its own requests.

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

class Audit(val owner: String)

abstract class RequestMarker

@ContributesTo(RequestMarker::class)
interface AuditBindings {
  @Provides
  @SingleIn(RequestMarker::class)
  fun audit(owner: String): Resource<Audit> = {
    events += "acquire audit for $owner"
    Audit(owner)
  }
}

// Only requests the audit lazily, so this graph acquires it on first use.
@GraphExtension(RequestMarker::class)
interface LazyRequestGraph {
  val audit: SuspendLazy<Audit>

  @GraphExtension.Factory
  fun interface Factory {
    suspend fun create(@Provides scope: Scope, @Provides owner: String): LazyRequestGraph
  }
}

// Requests the audit as a plain value, so this graph acquires it during creation.
@GraphExtension(RequestMarker::class)
interface EagerRequestGraph {
  val audit: Audit

  @GraphExtension.Factory
  fun interface Factory {
    suspend fun create(@Provides scope: Scope, @Provides owner: String): EagerRequestGraph
  }
}

@DependencyGraph(AppScope::class)
interface AppGraph {
  val lazyRequestGraphFactory: LazyRequestGraph.Factory
  val eagerRequestGraphFactory: EagerRequestGraph.Factory

  @DependencyGraph.Factory
  fun interface Factory {
    suspend fun create(@Provides scope: Scope): AppGraph
  }
}

fun box(): String {
  val graph = runBlocking { createGraphFactory<AppGraph.Factory>().create(Scope()) }

  val lazyRequest = runBlocking { graph.lazyRequestGraphFactory.create(Scope(), "lazy") }
  assertEquals(emptyList(), events)
  check(runBlocking { lazyRequest.audit.await() }.owner == "lazy")

  val eagerRequest = runBlocking { graph.eagerRequestGraphFactory.create(Scope(), "eager") }
  check(eagerRequest.audit.owner == "eager")
  assertEquals(listOf("acquire audit for lazy", "acquire audit for eager"), events)
  return "OK"
}
