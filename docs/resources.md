# Resource Bindings

A resource binding is a `@Provides` declaration that returns a resource, such as Arrow's `Resource<T>`. The binding provides `T`. The graph acquires each resource during creation and the resource's scope releases it.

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
  // Not suspend, because the graph acquired HttpClient while it was being created.
  val userClient: UserClient

  @DependencyGraph.Factory
  fun interface Factory {
    suspend fun create(@Provides scope: ResourceScope, @Provides config: HttpConfig): AppGraph
  }
}

suspend fun main() = resourceScope {
  val graph = createGraphFactory<AppGraph.Factory>().create(this, HttpConfig())
  graph.userClient.user("42")
} // HttpClient is closed here, after everything that depends on it.
```

Metro recognizes the alias from the provider's declared return type. A provider declared with the expanded function type is an ordinary binding of that function type. If a request for the value then has no binding, the missing-binding error lists that provider as a similar binding. Only the module that compiles the graph needs `resourceTypes`. Metro records the alias of every provider whose return type is an alias of a one-argument suspend function type, so providers in other modules are recognized too.

## Acquisition

The graph acquires every resource binding it uses before its factory returns. It acquires them in dependency order by invoking each resource with the graph's binding for its scope type. For Arrow, that's what `bind()` does, so the scope registers each release in the same order and releases dependents first.

If acquiring a resource fails, creation fails with that error. The scope still holds the releases of the resources that were acquired before the failure, so it releases them when it ends.

Reading a resource binding after creation returns the acquired instance and doesn't suspend. A resource provider can still depend on suspend bindings, because acquisition runs in a suspend context. `@OnGraphInit` callbacks run after every resource is acquired.

## Rules

- A resource binding must be scoped.
- A graph with resource bindings must be created through a factory function that suspends.
- The graph needs a binding for the resource's scope type, such as `ResourceScope`. Passing it to the factory with `@Provides` is the usual way.
- A resource binding can't contribute to a multibinding.

## Graph extensions

An extension acquires its own resources when its factory creates it. Give its factory its own scope with `@Provides`. Inside the extension, that binding replaces the parent's, like any other binding an extension provides. The extension's resources are then released when its scope ends, and the parent's stay open.

```kotlin
@GraphExtension(RequestScope::class)
interface RequestGraph {
  val session: Session

  @GraphExtension.Factory
  fun interface Factory {
    suspend fun create(@Provides scope: ResourceScope): RequestGraph
  }
}

suspend fun AppGraph.handleRequest() = resourceScope {
  val request = requestGraphFactory.create(this)
  request.session.handle()
} // The session is released here. The app graph's resources stay open.
```

An extension without its own scope binding uses the parent's, so its resources are released with the parent. Its resources can depend on the parent's, which the parent already acquired.
