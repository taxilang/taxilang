/*
 * Copyright (C) 2015 Square, Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.squareup.wire.schema

import okio.Path.Companion.toPath
import okio.fakefilesystem.FakeFileSystem

// This file is taken from
// https://raw.githubusercontent.com/square/wire/master/wire-library/wire-test-utils/src/main/java/com/squareup/wire/schema/RepoBuilder.kt
// However, as per this discussion: https://github.com/square/wire/discussions/2194, square stopped publishing.
// Cut down to building a schema, as the rest needs wire's code generators.

/**
 * Builds a repository of `.proto` and `.wire` files to create schemas for testing.
 */
class RepoBuilder {
   private val fs = FakeFileSystem()
   private val root = "/source".toPath()
   private val schemaLoader = SchemaLoader(fs)
   private var schema: Schema? = null

   fun add(name: String, protoFile: String): RepoBuilder {
      require(name.endsWith(".proto") || name.endsWith(".wire")) {
         "unexpected file extension: $name"
      }
      val resolvedPath = root / name.toPath()
      resolvedPath.parent?.let { fs.createDirectories(it) }
      fs.write(resolvedPath) {
         writeUtf8(protoFile)
      }
      return this
   }

   fun schema(): Schema {
      return schema ?: run {
         schemaLoader.initRoots(sourcePath = listOf(Location.get(root.toString())))
         schemaLoader.loadSchema().also { schema = it }
      }
   }
}
