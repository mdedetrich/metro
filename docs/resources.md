# Resource Bindings

A resource binding is a `@Provides` declaration that returns a resource, such as Arrow's `Resource<T>`. The binding provides `T`. The graph acquires a resource on its first request, like any other scoped suspend binding, and the resource's scope releases it.

!!! warning "Experimental"

    Resource bindings are experimental and require [suspend provider support](coroutines.md). Register the resource type aliases you use in the Metro Gradle configuration:

    ```kotlin
    metro {
      enableSuspendProviders.set(true)
      resourceTypes.add("arrow/fx/coroutines/Resource")
    }
    ```

## Declaring resource bindings

Each resource type is a type alias that expands to `suspend Scope.() -> T`. Arrow's `Resource<A>` is `suspend ResourceScope.() -> A`. A provider that returns one binds `T`, so code that depends on it injects a plain `T` and never sees the resource type.

```kotlin
@ContributesTo(AppScope::class)
@BindingContainer
object HttpBindings {
  @Provides
  @SingleIn(AppScope::class)
  fun httpClient(config: HttpConfig): Resource<HttpClient> =
    resource({ HttpClient(config) }) { client, _ -> client.close() }
}

@Inject
@SingleIn(AppScope::class)
class UserClient(private val http: HttpClient)

@DependencyGraph(AppScope::class)
interface AppGraph {
  // Suspends, because the first request acquires HttpClient.
  suspend fun userClient(): UserClient

  @DependencyGraph.Factory
  fun interface Factory {
    fun create(@Provides scope: ResourceScope, @Provides config: HttpConfig): AppGraph
  }
}

suspend fun main() = resourceScope {
  val graph = createGraphFactory<AppGraph.Factory>().create(this, HttpConfig())
  graph.userClient().user("42")
} // HttpClient is closed here, after everything that depends on it.
```

Metro recognizes the alias from the provider's declared return type. A provider declared with the expanded function type is an ordinary binding of that function type. If a request for the value then has no binding, the missing-binding error lists that provider as a similar binding. Only the module that compiles the graph needs `resourceTypes`. Metro records the alias of every provider whose return type is an alias of a one-argument suspend function type, so providers in other modules are recognized too.

## Acquisition

A resource binding is a scoped suspend binding. Creating the graph acquires nothing. The first request for a resource acquires it by invoking it with the graph's binding for its scope type. For Arrow, that's what `bind()` does, so the scope registers the release. Later requests return the same instance.

Metro resolves a provider's dependencies before it invokes the resource, so a resource's dependencies are acquired first. The scope releases in reverse order, so dependents are released before what they depend on.

Because acquiring a resource suspends, the usual [suspend rules](coroutines.md#how-suspension-propagates) apply. An accessor for a resource, or for anything that depends on one directly, must be `suspend`. A class that requests a resource through `SuspendLazy<T>` or `suspend () -> T` doesn't suspend to be created, and the resource is acquired when it first awaits it.

If acquiring a resource fails, the request fails with that error. The scope still holds the releases of the resources that were acquired before the failure, so it releases them when it ends. A later request tries again.

## Rules

- A resource binding must be scoped.
- The graph needs a binding for the resource's scope type, such as `ResourceScope`. Passing it to the factory with `@Provides` is the usual way.
- Requests for a resource follow the rules for suspend bindings.
- A resource binding can't contribute to a multibinding.

## Graph extensions

An extension acquires its own resources on their first request. Give its factory its own scope with `@Provides`. Inside the extension, that binding replaces the parent's, like any other binding an extension provides. The extension's resources are then released when its scope ends, and the parent's stay open.

```kotlin
@GraphExtension(RequestScope::class)
interface RequestGraph {
  suspend fun session(): Session

  @GraphExtension.Factory
  fun interface Factory {
    fun create(@Provides scope: ResourceScope): RequestGraph
  }
}

suspend fun AppGraph.handleRequest() = resourceScope {
  val request = requestGraphFactory.create(this)
  request.session().handle()
} // The session is released here. The app graph's resources stay open.
```

An extension without its own scope binding uses the parent's, so its resources are released with the parent. Its resources can depend on the parent's, which the parent acquires into its own scope.
