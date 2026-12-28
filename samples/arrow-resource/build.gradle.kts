// Copyright (C) 2026 Zac Sweers
// SPDX-License-Identifier: Apache-2.0
import dev.zacsweers.metro.gradle.ExperimentalMetroGradleApi

plugins {
  alias(libs.plugins.kotlin.jvm)
  id("dev.zacsweers.metro")
}

@OptIn(ExperimentalMetroGradleApi::class)
metro {
  enableSuspendProviders.set(true)
  resourceTypes.add("arrow/fx/coroutines/Resource")
  resourceAdapters.put(
    "arrow/fx/coroutines/Resource",
    "dev/zacsweers/metro/sample/arrow/ArrowResourceAdapter",
  )
  // Acquire resources with no dependency path between them at the same time.
  resourceAcquisitionConcurrency.set(16)
}

kotlin { compilerOptions { optIn.add("dev.zacsweers.metro.ExperimentalMetroCoroutinesApi") } }

dependencies {
  implementation(libs.arrow.fx.coroutines)
  implementation(libs.coroutines)
  testImplementation(libs.kotlin.test)
  testImplementation(libs.coroutines.test)
}
