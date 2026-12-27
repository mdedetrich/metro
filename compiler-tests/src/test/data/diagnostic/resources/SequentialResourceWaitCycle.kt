// ENABLE_SUSPEND_PROVIDERS
// RESOURCE_TYPES: Resource
// RENDER_DIAGNOSTICS_FULL_TEXT
// DESUGARED_PROVIDER_SEVERITY: NONE

// Sequential acquisition would read the cache before acquiring it, so the cycle is an error there
// too.

class Scope

typealias Resource<T> = suspend Scope.() -> T

class Database

class Cache(val database: Database)

@DependencyGraph(AppScope::class)
interface AppGraph {
  val cache: Cache

  // Reading the cache provider while acquiring makes the database wait for the cache.
  @Provides
  @SingleIn(AppScope::class)
  fun <!METRO_ERROR!>database<!>(cache: Provider<Cache>): Resource<Database> = { Database() }

  @Provides
  @SingleIn(AppScope::class)
  fun cache(database: Database): Resource<Cache> = { Cache(database) }

  @DependencyGraph.Factory
  fun interface Factory {
    suspend fun create(@Provides scope: Scope): AppGraph
  }
}
