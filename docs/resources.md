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

## Concurrent acquisition

By default, a graph acquires its eager resources one at a time in dependency order. Set `resourceAcquisitionConcurrency` above 1 to acquire resources with no dependency path between them at the same time:

```kotlin
metro {
  resourceAcquisitionConcurrency.set(4)
}
```

Each resource still waits for the resources its provider reaches through its dependencies, including through `Provider<T>` and `Lazy<T>`. At most that many acquisitions run at once. A waiting acquisition doesn't count toward the limit, so the limit can't deadlock.

A failure fails creation and cancels the acquisitions that are still running. The scope already holds the releases of everything acquired so far. The resource scope must accept concurrent use, which Arrow's `ResourceScope` does. The order between unrelated resources isn't deterministic, so sequential acquisition stays the default.

Two resources that wait for each other, for example through a `Provider<T>` that one of them reads while it acquires, are a compile error in both modes. Sequential acquisition would read a resource before acquiring it, and concurrent acquisition would deadlock. Metro can't tell whether a provider reads such a request while it acquires or only keeps it, so it reports every cycle of waits.

## Lazy resources

A resource binding that's only requested through `SuspendLazy<T>` or `suspend () -> T` is acquired on first use instead of during creation. The graph still owns it, and the consumer never sees the resource type.

```kotlin
@Inject
class ReportJob(private val client: SuspendLazy<ReportClient>) {
  suspend fun run() = client.await().export()
}
```

Any other request needs the value once the graph exists, so it makes the resource eager. That includes a plain `T`, `Provider<T>` and `Lazy<T>`. Requests from graph extensions count too.

Acquiring a resource outside the graph's scope is specific to each resource library, so a lazy resource needs a `ResourceAdapter` for its type alias. An adapter is an `object` with two functions. `allocate` acquires one resource on its own and returns it with its release. `onRelease` registers a release with a scope. Configure it next to the alias:

```kotlin
metro {
  resourceTypes.add("arrow/fx/coroutines/Resource")
  resourceAdapters.put("arrow/fx/coroutines/Resource", "com/example/ArrowResources")
}
```

The graph keeps a registry of the lazy resources it acquired. It registers the registry's close step with the scope after it acquires its eager resources, so the scope closes the registry first. Lazy resources are released in reverse acquisition order, before the eager resources they can depend on.

- Concurrent first requests share one acquisition.
- A failed or cancelled acquisition isn't cached, so the next request tries again. The adapter releases whatever the failed attempt acquired.
- Once the scope starts releasing, a lazy resource that wasn't acquired yet can't be. The request fails instead of acquiring something nothing would release.
- Closing waits for acquisitions that are already running and releases them too.
- A lazy resource is available once creation finishes. An eager resource that awaits a lazy one while it's being acquired fails with an error.

## Rules

- A resource binding must be scoped.
- A graph with resource bindings must be created through a factory function that suspends.
- The graph needs a binding for the resource's scope type, such as `ResourceScope`. Passing it to the factory with `@Provides` is the usual way.
- A resource binding can't contribute to a multibinding.
- Eager resources can't wait for each other in a cycle, including through `Provider<T>` and `Lazy<T>`.
- A lazy resource's type alias needs an object in `resourceAdapters` that implements `ResourceAdapter` for the resource's scope type.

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

An extension without its own scope binding uses the parent's, so its resources are released with the parent. A lazy resource that an extension declares uses the extension's scope binding too, so it's released with the extension. Its resources can depend on the parent's, which the parent already acquired.
