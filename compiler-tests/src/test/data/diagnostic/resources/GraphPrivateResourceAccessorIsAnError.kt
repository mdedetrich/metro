// ENABLE_SUSPEND_PROVIDERS
// RESOURCE_TYPES: Resource
// RUN_PIPELINE_TILL: FIR2IR
// RENDER_IR_DIAGNOSTICS_FULL_TEXT

// A graph-private resource binding is private by the value type it binds.

class Scope

typealias Resource<T> = suspend Scope.() -> T

class Database

@DependencyGraph(AppScope::class)
interface AppGraph {
  suspend fun <!PRIVATE_BINDING_ERROR!>database<!>(): Database

  @GraphPrivate
  @Provides
  @SingleIn(AppScope::class)
  fun provideDatabase(): Resource<Database> = { Database() }

  @DependencyGraph.Factory
  fun interface Factory {
    fun create(@Provides scope: Scope): AppGraph
  }
}
