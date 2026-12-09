package lang.taxi.generators

import lang.taxi.services.Service
import lang.taxi.types.CompilationUnit
import lang.taxi.types.ParameterizedName
import lang.taxi.types.Type

typealias SourceFileName = String

/**
 * When generating taxi code, this provides a map from the generated members
 * to the original source file they came from - and, for generators that record it,
 * to the element within that file ([locations]).
 *
 * [types] and [services] answer "which file(s) do I re-parse to work with this member"
 * (Protobuf / Avro serde). [locations] answers "where in the source is this member", as the
 * same [CompilationUnit] the generated objects carry (the source's name and language, the
 * element's own text, and its line and column), keyed so a consumer holding only the
 * generated text can look it up. It's what a `SourceAnnotator` needs to write taxi metadata
 * back into the source.
 *
 * A project's files in other formats give one when they're converted
 * (see [lang.taxi.packages.TranspileResult.sourceMap]).
 */
data class SourceMap(
   val types: Map<ParameterizedName, List<SourceFileName>>,
   val services: Map<ParameterizedName, List<SourceFileName>>,
   val locations: Map<MemberRef, CompilationUnit> = emptyMap()
) {

   fun locationOf(member: MemberRef): CompilationUnit? = locations[member]

   fun contains(name: ParameterizedName): Boolean {
      return containsType(name) || containsService(name)
   }

   fun containsType(name: ParameterizedName): Boolean = types.containsKey(name)
   fun containsService(name: ParameterizedName): Boolean = services.containsKey(name)

   fun getSourceFileName(name: ParameterizedName): List<SourceFileName> {
      return types[name] ?: services[name] ?: error("$name not found in this source map")
   }

   fun getSourceFileNameForType(name: ParameterizedName): List<SourceFileName> {
      return types[name] ?: error("$name not found in this source map")
   }

   companion object {
      val EMPTY = SourceMap(emptyMap(), emptyMap())
      fun forMembers(
         fileName: SourceFileName,
         types: Collection<Type> = emptyList(),
         services: Collection<Service> = emptyList()
      ): SourceMap {
         return forMembers(listOf(fileName), types, services)
      }

      fun forMembers(
         fileNames: List<SourceFileName>,
         types: Collection<Type> = emptyList(),
         services: Collection<Service> = emptyList()
      ): SourceMap {
         return SourceMap(
            types = types.associate { it.toQualifiedName().parameterizedName to fileNames },
            services = services.associate { it.toQualifiedName().parameterizedName to fileNames }
         )
      }
   }

   val isEmpty = types.isEmpty() && services.isEmpty()
   val isNotEmpty = !isEmpty

   fun combine(other: SourceMap): SourceMap {
      return SourceMap(
         types + other.types,
         services + other.services,
         locations + other.locations
      )
   }
}
