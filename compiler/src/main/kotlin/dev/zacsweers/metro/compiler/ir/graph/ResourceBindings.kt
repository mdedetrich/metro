// Copyright (C) 2026 Zac Sweers
// SPDX-License-Identifier: Apache-2.0
package dev.zacsweers.metro.compiler.ir.graph

import dev.zacsweers.metro.compiler.MetroIds
import dev.zacsweers.metro.compiler.graph.WrappedType
import dev.zacsweers.metro.compiler.ir.IrContextualTypeKey
import dev.zacsweers.metro.compiler.ir.IrMetroContext
import dev.zacsweers.metro.compiler.ir.IrTypeKey
import dev.zacsweers.metro.compiler.ir.ProviderFactory
import dev.zacsweers.metro.compiler.ir.builtinsFinderCompat
import dev.zacsweers.metro.compiler.ir.renderForDiagnostic
import dev.zacsweers.metro.compiler.ir.reportCompat
import dev.zacsweers.metro.compiler.ir.sourceGraphIfMetroGraph
import dev.zacsweers.metro.compiler.ir.transformers.ValidationResult
import org.jetbrains.kotlin.fir.backend.FirMetadataSource
import org.jetbrains.kotlin.fir.types.abbreviatedType
import org.jetbrains.kotlin.fir.types.classId
import org.jetbrains.kotlin.fir.types.coneTypeOrNull
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrDeclarationWithName
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.irAttribute
import org.jetbrains.kotlin.ir.types.IrSimpleType
import org.jetbrains.kotlin.ir.types.IrType
import org.jetbrains.kotlin.ir.types.typeOrNull
import org.jetbrains.kotlin.ir.types.typeWith
import org.jetbrains.kotlin.ir.util.defaultType
import org.jetbrains.kotlin.ir.util.isObject
import org.jetbrains.kotlin.ir.util.isSubtypeOf
import org.jetbrains.kotlin.ir.util.isSuspendFunction
import org.jetbrains.kotlin.name.ClassId

/**
 * The resource bindings this graph owns, in the order it acquires them. A dependency always comes
 * before the resources that depend on it. Validation sets this, and creators read it to decide
 * whether they have to call `metroInit()`.
 */
internal var IrClass.resourceBindingKeys: List<IrTypeKey>? by irAttribute(copyByDefault = false)

/**
 * The lazily acquired resource bindings this graph owns. It attaches each one to a registry for its
 * alias during creation. Validation sets this.
 */
internal var IrClass.lazyResourceBindingKeys: List<IrTypeKey>? by irAttribute(copyByDefault = false)

/**
 * For concurrent acquisition, the eager resources that each eager resource waits for. Null when the
 * graph acquires its resources sequentially. Validation sets this.
 */
internal var IrClass.resourceAcquisitionWaits: Map<IrTypeKey, Set<IrTypeKey>>? by
  irAttribute(copyByDefault = false)

/**
 * Returns the resource binding for this provider, or null if it isn't one.
 *
 * FIR records the return type's alias because IR has already expanded it. The alias must expand to
 * `suspend Scope.() -> T`. The binding provides `T` with the provider's qualifier, and it depends
 * on `Scope` as well as the provider's own parameters.
 */
context(context: IrMetroContext)
internal fun ProviderFactory.resourceBindingOrNull(): IrBinding.Resource? {
  // Graphs can be validated in parallel, and computing the binding can report errors once.
  synchronized(this) {
    resourceBindingCache?.let {
      return it.binding
    }

    val binding = computeResourceBinding()
    resourceBindingCache = ProviderFactory.ResourceBindingCache(binding)
    return binding
  }
}

/**
 * The key this provider binds. That's the value type for a resource provider and the provider's own
 * type key otherwise.
 */
context(context: IrMetroContext)
internal fun ProviderFactory.boundTypeKey(): IrTypeKey = resourceBindingOrNull()?.typeKey ?: typeKey

context(context: IrMetroContext)
private fun ProviderFactory.computeResourceBinding(): IrBinding.Resource? {
  val alias = (this as? ProviderFactory.Metro)?.returnTypeAlias ?: return null
  val aliasId = ClassId.fromString(alias)
  if (aliasId !in context.options.resourceTypes) {
    return null
  }

  val declaration = realDeclaration as? IrDeclarationWithName ?: function
  val shape = typeKey.type.resourceShapeOrNull()
  if (shape == null) {
    context.reportCompat(
      declaration,
      context.metroDiagnostics.METRO_ERROR,
      "Resource type ${aliasId.asFqNameString()} must expand to a `suspend Scope.() -> T` " +
        "function type.",
    )
    return null
  }

  if (annotations.isIntoMultibinding) {
    context.reportCompat(
      declaration,
      context.metroDiagnostics.METRO_ERROR,
      "Resource bindings can't contribute to multibindings.",
    )
    return null
  }

  return IrBinding.Resource(
    provided = providedBinding,
    contextualTypeKey = IrContextualTypeKey(IrTypeKey(shape.second, typeKey.qualifier)),
    scopeKey = IrContextualTypeKey(IrTypeKey(shape.first)),
    alias = aliasId,
  )
}

/** Splits `suspend Scope.() -> T` into its scope and value types. */
private fun IrType.resourceShapeOrNull(): Pair<IrType, IrType>? {
  val type = this as? IrSimpleType ?: return null
  if (!type.isSuspendFunction()) {
    return null
  }

  // A suspend function type with one parameter has the parameter type and then the return type.
  val arguments = type.arguments.map { it.typeOrNull ?: return null }
  if (arguments.size != 2) {
    return null
  }

  return arguments[0] to arguments[1]
}

/**
 * Checks the resource bindings that [node] owns and records the order it acquires them in. Returns
 * false after reporting an error.
 *
 * A resource binding must be scoped, because the graph holds one acquired instance for its whole
 * lifetime. The graph acquires its eager resources before its creator returns, and it sets up its
 * lazy ones then too, so the creator must suspend. This also decides which resources are lazy. A
 * lazy resource needs a configured adapter.
 */
context(context: IrMetroContext)
internal fun validateResourceBindings(
  node: GraphNode.Local,
  bindingGraph: IrBindingGraph,
  sortedKeys: List<IrTypeKey>,
  reachableKeys: Set<IrTypeKey>,
  children: List<ValidationResult>,
): Boolean {
  val resources =
    sortedKeys
      .filter { it in reachableKeys }
      .mapNotNull { bindingGraph.findBinding(it) as? IrBinding.Resource }
  if (resources.isEmpty()) {
    return true
  }

  var isValid = true
  for (resource in resources) {
    if (resource.scope == null) {
      context.reportCompat(
        resource.reportableDeclaration,
        context.metroDiagnostics.METRO_ERROR,
        "Resource binding ${resource.typeKey.renderForDiagnostic(short = false)} must be scoped. " +
          "The graph acquires it once and keeps it until its scope releases it.",
      )
      isValid = false
    }
  }

  val graphDeclaration = node.sourceGraph.sourceGraphIfMetroGraph
  val graphName = graphDeclaration.name.asString()
  if (!context.options.enableSuspendProviders) {
    context.reportCompat(
      graphDeclaration,
      context.metroDiagnostics.METRO_ERROR,
      "Graph $graphName has resource bindings, which require suspend provider support. Enable " +
        "it with the `enableSuspendProviders` option.",
    )
    return false
  }

  val creationFunction = node.resourceCreationFunction()
  if (creationFunction?.isSuspend != true) {
    context.reportCompat(
      sequenceOf(creationFunction, graphDeclaration),
      context.metroDiagnostics.METRO_ERROR,
      "Graph $graphName acquires resource bindings during creation, so it must be created " +
        "through a factory function that suspends.",
    )
    return false
  }

  classifyLazyResources(resources, bindingGraph, reachableKeys, children)
  for (resource in resources) {
    if (resource.isLazy && !hasLazyResourceSupport(resource)) {
      isValid = false
    }
  }

  if (!isValid) {
    return false
  }

  val [lazy, eager] = resources.partition { it.isLazy }
  val graphClass = node.metroGraphOrFail
  graphClass.lazyResourceBindingKeys = lazy.map { it.typeKey }
  // Both acquisition modes order each resource after the resources it waits for.
  val waits = resourceAcquisitionWaits(eager, bindingGraph)
  val order = orderForAcquisition(eager, waits) ?: return false
  graphClass.resourceBindingKeys = order

  val acquiresConcurrently = context.options.resourceAcquisitionConcurrency > 1 && eager.size > 1
  if (acquiresConcurrently) {
    graphClass.resourceAcquisitionWaits = waits
  }

  return true
}

/**
 * Finds the eager resources that each of [eager] reaches through its provider's dependencies. A
 * resource has to be acquired after them, because its provider can read them while it acquires.
 *
 * The walk stops at a resource, because that resource waits for its own dependencies. It follows
 * deferred requests too, since a provider can invoke them while it acquires.
 */
private fun resourceAcquisitionWaits(
  eager: List<IrBinding.Resource>,
  bindingGraph: IrBindingGraph,
): Map<IrTypeKey, Set<IrTypeKey>> {
  val eagerKeys = eager.mapTo(mutableSetOf()) { it.typeKey }
  return eager.associate { resource ->
    val waits = mutableSetOf<IrTypeKey>()
    val visited = mutableSetOf(resource.typeKey)
    val pending = ArrayDeque(resource.provided.dependencies.map { it.typeKey })
    while (pending.isNotEmpty()) {
      val key = pending.removeFirst()
      if (!visited.add(key)) {
        continue
      }

      val binding = bindingGraph.findBinding(key) ?: continue
      if (binding is IrBinding.Resource) {
        if (key in eagerKeys) {
          waits += key
        }
        continue
      }
      binding.dependencies.mapTo(pending) { it.typeKey }
    }
    resource.typeKey to waits
  }
}

/**
 * Orders [eager] so each resource comes after the ones it waits for, keeping dependency order
 * otherwise. Returns null after reporting an error if resources wait for each other in a cycle.
 * Sequential acquisition would read a resource before acquiring it, and concurrent acquisition
 * would deadlock.
 *
 * Metro can't tell whether a provider reads a deferred request while it acquires or only keeps it,
 * so it reports every such cycle.
 */
context(context: IrMetroContext)
private fun orderForAcquisition(
  eager: List<IrBinding.Resource>,
  waits: Map<IrTypeKey, Set<IrTypeKey>>,
): List<IrTypeKey>? {
  val order = mutableListOf<IrTypeKey>()
  val visiting = mutableSetOf<IrTypeKey>()
  val done = mutableSetOf<IrTypeKey>()
  val bindings = eager.associateBy { it.typeKey }

  fun visit(key: IrTypeKey): Boolean {
    if (key in done) {
      return true
    }

    if (!visiting.add(key)) {
      context.reportCompat(
        bindings.getValue(key).reportableDeclaration,
        context.metroDiagnostics.METRO_ERROR,
        "Resource binding ${key.renderForDiagnostic(short = false)} waits for itself through " +
          "other resources, so the graph can't acquire it. A resource provider waits for every " +
          "resource it depends on, including through `Provider<T>` and `Lazy<T>`, because it " +
          "can read them while it acquires.",
      )
      return false
    }

    for (wait in waits.getValue(key)) {
      if (!visit(wait)) {
        return false
      }
    }
    visiting -= key
    done += key
    order += key
    return true
  }

  for (resource in eager) {
    if (!visit(resource.typeKey)) {
      return null
    }
  }
  return order
}

/**
 * Marks each resource that's only requested as `SuspendLazy<T>` or `suspend () -> T` as lazy. Any
 * other request needs the value once the graph exists, so it keeps the resource eager.
 *
 * The requests are this graph's roots, the dependencies of every reachable binding, and the same
 * requests in descendant graphs that inherit the resource. Child graphs are validated before their
 * parent, so their requests are already known.
 */
private fun classifyLazyResources(
  resources: List<IrBinding.Resource>,
  bindingGraph: IrBindingGraph,
  reachableKeys: Set<IrTypeKey>,
  children: List<ValidationResult>,
) {
  val resourceKeys = resources.mapTo(mutableSetOf()) { it.typeKey }
  val requestedKeys = mutableSetOf<IrTypeKey>()
  val eagerKeys = mutableSetOf<IrTypeKey>()

  fun record(request: IrContextualTypeKey) {
    val key = request.typeKey
    if (key !in resourceKeys) {
      return
    }

    requestedKeys += key
    if (!request.defersSuspendAcquisition()) {
      eagerKeys += key
    }
  }

  bindingGraph.requests(reachableKeys).forEach(::record)
  descendantRequests(children, resourceKeys).forEach(::record)

  for (resource in resources) {
    val isRequested = resource.typeKey in requestedKeys
    val isNeededEagerly = resource.typeKey in eagerKeys
    resource.isLazy = isRequested && !isNeededEagerly
  }
}

/** The requests of [graph]'s roots and of the dependencies of its [reachableKeys]. */
private fun IrBindingGraph.requests(reachableKeys: Set<IrTypeKey>): Sequence<IrContextualTypeKey> =
  rootContextKeys() + reachableKeys.asSequence().flatMap { findBinding(it)?.dependencies.orEmpty() }

/**
 * Requests for [keys] in [children] and their descendants. A graph that declares its own binding
 * for a key shadows the parent's, so its requests and its descendants' don't count for that key.
 */
private fun descendantRequests(
  children: List<ValidationResult>,
  keys: Set<IrTypeKey>,
): Sequence<IrContextualTypeKey> =
  children.asSequence().flatMap { child ->
    val inheritedKeys = keys - child.node.directlyProvidedKeys
    if (inheritedKeys.isEmpty()) {
      emptySequence()
    } else {
      val ownRequests =
        child.bindingGraph.requests(child.sealResult.reachableKeys).filter {
          it.typeKey in inheritedKeys
        }
      ownRequests + descendantRequests(child.childValidationResults, inheritedKeys)
    }
  }

/** True for a `SuspendLazy<T>` or `suspend () -> T` request of the value itself. */
private fun IrContextualTypeKey.defersSuspendAcquisition(): Boolean {
  val innerType =
    when (val wrapped = wrappedType) {
      is WrappedType.SuspendLazy -> wrapped.innerType
      is WrappedType.SuspendProvider -> wrapped.innerType
      else -> return false
    }
  return innerType is WrappedType.Canonical
}

/** Reports an error unless the runtime and a configured adapter can acquire [resource] lazily. */
context(context: IrMetroContext)
private fun hasLazyResourceSupport(resource: IrBinding.Resource): Boolean {
  val resourceName = resource.typeKey.renderForDiagnostic(short = false)
  val aliasName = resource.alias.asFqNameString()
  val resourceAdapter = context.metroSymbols.resourceAdapter
  if (context.metroSymbols.lazyResource == null || resourceAdapter == null) {
    context.reportCompat(
      resource.reportableDeclaration,
      context.metroDiagnostics.METRO_ERROR,
      "Resource binding $resourceName is only requested lazily, which needs Metro's " +
        "runtime-coroutines artifact.",
    )
    return false
  }

  val adapterId = context.options.resourceAdapters[resource.alias]
  if (adapterId == null) {
    context.reportCompat(
      resource.reportableDeclaration,
      context.metroDiagnostics.METRO_ERROR,
      "Resource binding $resourceName is only requested through `SuspendLazy` or a suspend " +
        "provider, so the graph acquires it on first use. That needs a `ResourceAdapter` for " +
        "$aliasName. Configure one with the `resourceAdapters` option.",
    )
    return false
  }

  // The registry passes the graph's scope to the adapter, so it must accept that scope type.
  val adapter = context.builtinsFinderCompat().findClass(adapterId)?.owner
  val scopeType = resource.scopeKey.typeKey.type
  val expectedType = resourceAdapter.typeWith(scopeType)
  val isObject = adapter?.isObject == true
  val isAdapterForScope =
    adapter?.defaultType?.isSubtypeOf(expectedType, context.irTypeSystemContext) == true
  val isValidAdapter = isObject && isAdapterForScope
  if (!isValidAdapter) {
    context.reportCompat(
      resource.reportableDeclaration,
      context.metroDiagnostics.METRO_ERROR,
      "Resource adapter ${adapterId.asFqNameString()} for $aliasName must be an object that " +
        "implements `ResourceAdapter<${resource.scopeKey.typeKey.renderForDiagnostic(short = false)}>`.",
    )
    return false
  }

  return true
}

/** The function that creates this graph. Dynamic graphs implement the factory they replace. */
private fun GraphNode.Local.resourceCreationFunction(): IrSimpleFunction? {
  metroGraph?.generatedDynamicGraphData?.factoryFunction?.let {
    return it
  }

  val factory = originalCreator ?: creator as? GraphNode.Creator.Factory
  return factory?.function
}

/**
 * Reads the type alias of [function]'s declared return type from its FIR declaration, if it expands
 * to a `suspend Scope.() -> T` shape.
 *
 * FIR keeps the alias on the expanded type. IR has lost it by the time it builds binding graphs.
 * The provider factory generator records the alias in `@CallableMetadata` too, but it doesn't run
 * when Metro generates factory classes in IR. Like that generator, this doesn't filter by
 * `resourceTypes`, because the graph that reads the alias can be in another module.
 */
internal fun firResourceAlias(function: IrSimpleFunction): String? {
  val property = function.correspondingPropertySymbol?.owner
  val declaration =
    (function.metadata as? FirMetadataSource.Function)?.fir
      ?: (property?.metadata as? FirMetadataSource.Property)?.fir
      ?: return null
  val type = declaration.returnTypeRef.coneTypeOrNull ?: return null
  val alias = type.abbreviatedType?.classId ?: return null
  return alias.takeIf { type.classId == MetroIds.ClassIds.SuspendFunction1 }?.asString()
}
