// ENABLE_SUSPEND_PROVIDERS
// RESOURCE_TYPES: Resource
// RESOURCE_ADAPTERS: Resource=ClassAdapter
// RENDER_DIAGNOSTICS_FULL_TEXT

class Scope

typealias Resource<T> = suspend Scope.() -> T

class ClassAdapter : ResourceAdapter<Scope> {
  override suspend fun <T> allocate(resource: suspend Scope.() -> T): AllocatedResource<T> =
    AllocatedResource(Scope().resource()) {}

  override suspend fun onRelease(scope: Scope, release: suspend (failure: Throwable?) -> Unit) {}
}

class ReportClient

@DependencyGraph(AppScope::class)
interface AppGraph {
  val reportClient: SuspendLazy<ReportClient>

  @Provides
  @SingleIn(AppScope::class)
  fun <!METRO_ERROR!>reportClient<!>(): Resource<ReportClient> = { ReportClient() }

  @DependencyGraph.Factory
  fun interface Factory {
    suspend fun create(@Provides scope: Scope): AppGraph
  }
}
