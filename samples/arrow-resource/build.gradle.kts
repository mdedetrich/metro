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
}

kotlin { compilerOptions { optIn.add("dev.zacsweers.metro.ExperimentalMetroCoroutinesApi") } }

dependencies {
  implementation(libs.arrow.fx.coroutines)
  implementation(libs.coroutines)
  testImplementation(libs.kotlin.test)
  testImplementation(libs.coroutines.test)
}
