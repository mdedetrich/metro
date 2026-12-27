// ENABLE_SUSPEND_PROVIDERS
// RESOURCE_TYPES: Resource
// RUN_PIPELINE_TILL: FIR2IR
// RENDER_IR_DIAGNOSTICS_FULL_TEXT

// Acquiring a resource suspends, so a resource binding is a suspend binding. A plain accessor for
// it, or for anything that depends on it directly, is an error like for any suspend binding.

class Scope

typealias Resource<T> = suspend Scope.() -> T

class Connection

@DependencyGraph(AppScope::class)
interface AppGraph {
  val <!SUSPEND_BINDING_FROM_NON_SUSPEND_ACCESSOR!>connection<!>: Connection

  @Provides @SingleIn(AppScope::class) fun connection(): Resource<Connection> = { Connection() }

  @DependencyGraph.Factory
  fun interface Factory {
    fun create(@Provides scope: Scope): AppGraph
  }
}
