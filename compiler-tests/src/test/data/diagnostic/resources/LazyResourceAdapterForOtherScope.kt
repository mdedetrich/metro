// ENABLE_SUSPEND_PROVIDERS
// RESOURCE_TYPES: Resource
// RESOURCE_ADAPTERS: Resource=OtherScopeAdapter
// RENDER_DIAGNOSTICS_FULL_TEXT

// The adapter receives the graph's scope, so it must accept the resource's scope type.

class Scope

class OtherScope

typealias Resource<T> = suspend Scope.() -> T

object OtherScopeAdapter : ResourceAdapter<OtherScope> {
  override suspend fun <T> allocate(resource: suspend OtherScope.() -> T): AllocatedResource<T> =
    AllocatedResource(OtherScope().resource()) {}

  override suspend fun onRelease(scope: OtherScope, release: suspend (failure: Throwable?) -> Unit) {}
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
