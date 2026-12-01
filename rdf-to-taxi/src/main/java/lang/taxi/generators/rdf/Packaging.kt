package lang.taxi.generators.rdf

import lang.taxi.TaxiDocument
import lang.taxi.generators.SchemaWriter
import lang.taxi.ontology.Relationship
import lang.taxi.packages.TaxiPackageProject
import lang.taxi.types.Arrays
import lang.taxi.types.Concept
import lang.taxi.types.ObjectType
import lang.taxi.types.Type
import lang.taxi.writers.ConfigWriter
import org.eclipse.rdf4j.model.IRI
import org.eclipse.rdf4j.model.Literal
import org.eclipse.rdf4j.model.vocabulary.OWL
import org.eclipse.rdf4j.model.vocabulary.RDFS

/**
 * An `owl:Ontology` declaration: the header of an ontology module.
 */
data class OntologyHeader(
   val iri: String,
   val label: String?,
   val versionInfo: String?,
   val imports: List<String>
)

/**
 * One Taxi package of generated sources, ready to be written next to its `taxi.conf`.
 *
 * [sources] maps a file name (relative to the package's source root) to its content.
 * [dependencies] maps each package this one needs to its version.
 */
data class GeneratedPackage(
   val name: String,
   val version: String,
   val ontologies: List<String>,
   val dependencies: Map<String, String>,
   val sources: Map<String, String>
) {
   companion object {
      const val SOURCE_ROOT = "src/"

      /**
       * The directory a package is written to, inside the output directory.  eg: `acme-ontology-fi` for `acme/ontology-fi`.
       */
      fun directoryNameFor(packageName: String): String = packageName.replace('/', '-')
   }

   /**
    * The directory the package is written to, inside the output directory.  eg: `acme-ontology-fi` for `acme/ontology-fi`.
    */
   val directoryName: String
      get() = directoryNameFor(name)

   val taxiConf: String
      get() = ConfigWriter().writeMinimal(
         TaxiPackageProject(name = name, version = version, sourceRoot = SOURCE_ROOT, dependencies = dependencies)
      )
}

/**
 * Decides which package each generated declaration goes in, and writes each package's sources and `taxi.conf`.
 *
 * - By default there's one package per `owl:Ontology`, named `<packageOrganisation>/<last part of the ontology IRI>`.
 *   The profile's `packages` setting groups ontology modules into packages instead.
 * - A term belongs to the package of the ontology that defines it (`rdfs:isDefinedBy`), or failing that, the ontology
 *   whose IRI is the longest prefix of the term's IRI.  Terms that match no ontology go in the default package,
 *   `<packageOrganisation>/shared` unless the profile sets `defaultPackage`.
 * - A package's version comes from `owl:versionInfo` when it reads as a version number (`2026.3` becomes `2026.3.0`),
 *   otherwise from the profile.
 * - A package depends on the packages whose declarations it refers to, on the packages of the ontologies its ontologies
 *   import, and on the package holding the RDF annotations.
 */
internal class Packaging(
   private val graph: OntologyGraph,
   private val text: TermText,
   private val profile: RdfImportProfile,
   private val report: ImportReportBuilder
) {
   companion object {
      private val versionPattern = Regex("^v?(\\d+)(?:\\.(\\d+))?(?:\\.(\\d+))?([-+][0-9A-Za-z.+-]+)?$")

      /**
       * Reads a version number, padding it to three parts.  eg: `2026.3` becomes `2026.3.0`.  Null if it isn't a version.
       */
      fun normaliseVersion(text: String): String? {
         val match = versionPattern.matchEntire(text.trim()) ?: return null
         val (major, minor, patch, suffix) = match.destructured
         return "$major.${minor.ifEmpty { "0" }}.${patch.ifEmpty { "0" }}$suffix"
      }
   }

   private data class PackagePlan(val name: String, val ontologies: List<String>)

   val headers: List<OntologyHeader> = graph.subjectsOfType(OWL.ONTOLOGY).map { ontology ->
      val header = OntologyHeader(
         iri = ontology.stringValue(),
         label = text.label(ontology),
         versionInfo = graph.objects(ontology, OWL.VERSIONINFO).filterIsInstance<Literal>().map { it.label }.sorted().firstOrNull(),
         imports = graph.iriObjects(ontology, OWL.IMPORTS).map { it.stringValue() }
      )
      // The rest of an ontology's header (authors, licences, and so on) is metadata, not axioms
      graph.markUsed(ontology)
      header
   }

   private val plans: List<PackagePlan> = planPackages()
   /**
    * The package for terms no loaded ontology defines: the profile's `defaultPackage`, or else `<packageOrganisation>/shared`.
    */
   private val defaultPackage: String = profile.defaultPackage ?: "${profile.packageOrganisation}/shared"

   private fun planPackages(): List<PackagePlan> {
      if (profile.packages.isNotEmpty()) {
         return profile.packages.entries.sortedBy { it.key }.map { (name, ontologies) -> PackagePlan(name, ontologies) }
      }
      if (headers.isEmpty()) {
         return listOf(PackagePlan(profile.defaultPackage ?: "${profile.packageOrganisation}/ontology", emptyList()))
      }
      val usedNames = mutableSetOf<String>()
      return headers.sortedBy { it.iri }.map { header ->
         val lastSegment = header.iri.trimEnd('/', '#').substringAfterLast('/').substringAfterLast('#')
            .replace(Regex("[^A-Za-z0-9._-]+"), "-").ifEmpty { "ontology" }
         val wanted = "${profile.packageOrganisation}/$lastSegment"
         val name = generateSequence(1) { it + 1 }.map { if (it == 1) wanted else "$wanted-$it" }.first { usedNames.add(it) }
         PackagePlan(name, listOf(header.iri))
      }
   }

   /**
    * The name of the package a term is written into.
    */
   fun packageOfTerm(term: IRI): String = packageFor(term.stringValue(), mutableListOf())

   /**
    * The package a term belongs to.  [unassigned] collects terms that match no ontology, so they can be reported together.
    */
   private fun packageFor(termIri: String, unassigned: MutableList<String>): String {
      // With no ontology headers, there's only one package, and everything belongs in it
      plans.singleOrNull()?.takeIf { it.ontologies.isEmpty() }?.let { return it.name }
      val term = graph.model.valueFactory().createIRI(termIri)
      val definedBy = graph.iriObjects(term, RDFS.ISDEFINEDBY).map { it.stringValue() }
      plans.firstOrNull { plan -> definedBy.any { it in plan.ontologies } }?.let { return it.name }
      return plans
         .flatMap { plan -> plan.ontologies.map { ontology -> ontology to plan.name } }
         .filter { (ontology, _) -> termIri.startsWith(ontology) || termIri.startsWith(ontology.trimEnd('/', '#') + "#") }
         .maxByOrNull { (ontology, _) -> ontology.length }
         ?.second
         ?: defaultPackage.also { unassigned.add(termIri) }
   }

   private fun versionOf(plan: PackagePlan): Pair<String, String> {
      val fromOntology = headers.filter { it.iri in plan.ontologies }.sortedBy { it.iri }
         .firstNotNullOfOrNull { header -> header.versionInfo?.let { normaliseVersion(it) } }
      return if (fromOntology != null) {
         fromOntology to "version from owl:versionInfo"
      } else {
         profile.version to "version from the profile"
      }
   }

   /**
    * Splits the generated document into packages.  [sourceIris] maps each declaration's qualified name to the IRI it was imported from.
    */
   private var packageByDeclaration: Map<String, String> = emptyMap()

   /**
    * The package a generated declaration was put in, once [buildPackages] has run.
    */
   fun packageOf(qualifiedName: String): String? = packageByDeclaration[qualifiedName]

   fun buildPackages(document: TaxiDocument, sourceIris: Map<String, String>, schemaWriter: SchemaWriter): List<GeneratedPackage> {
      val unassigned = mutableListOf<String>()
      packageByDeclaration = sourceIris.mapValues { (_, iri) -> packageFor(iri, unassigned) }
      if (unassigned.isNotEmpty()) {
         report.add(
            ReportCode.PACKAGE_UNASSIGNED,
            unassigned.distinct().sorted(),
            detail = "no ontology in the loaded files defines these terms, so they were put in $defaultPackage"
         )
      }
      val versions = plans.associate { it.name to versionOf(it) }
      // Packages with nothing in them aren't written, so nothing can depend on them
      val packageNames = packageByDeclaration.values.distinct().sorted()

      val packages = packageNames.mapNotNull { packageName ->
         val types = document.types.filter { packageByDeclaration[it.qualifiedName] == packageName }
         val relationships = document.relationships.filter { packageByDeclaration[it.qualifiedName] == packageName }
         if (types.isEmpty() && relationships.isEmpty()) return@mapNotNull null
         val plan = plans.firstOrNull { it.name == packageName }

         val referencedPackages = (types.flatMap { referencedNames(it) } + relationships.flatMap { referencedNames(it) })
            .mapNotNull { packageByDeclaration[it] }
         val importedPackages = plan?.ontologies.orEmpty()
            .flatMap { ontology -> headers.filter { it.iri == ontology }.flatMap { it.imports } }
            .mapNotNull { imported -> plans.firstOrNull { imported in it.ontologies }?.name }
         val dependencies = (referencedPackages + importedPackages)
            .filter { it != packageName && it in packageNames }
            .distinct()
            .sorted()
            .associateWith { versions[it]?.first ?: profile.version }
         val (version, versionSource) = versions[packageName] ?: (profile.version to "version from the profile")

         report.add(
            ReportCode.PACKAGE,
            plan?.ontologies.orEmpty().ifEmpty { listOf(packageName) },
            detail = "$version ($versionSource)",
            taxiName = packageName
         )
         GeneratedPackage(
            name = packageName,
            version = version,
            ontologies = plan?.ontologies.orEmpty(),
            dependencies = mapOf(profile.annotationsPackage to RdfAnnotations.VERSION) + dependencies,
            sources = sourcesByNamespace(types, relationships, schemaWriter)
         )
      }
      checkDirectoryNames(packages)
      reportCycles(packages)
      return packages
   }

   /**
    * Each package is written to a directory named after it, with `/` replaced by `-`, so two package names can
    * want the same directory (eg: `a-b/c` and `a/b-c`).  Writing both would replace one with the other, so it's an error.
    */
   private fun checkDirectoryNames(packages: List<GeneratedPackage>) {
      val clashes = (packages + annotationsPackage())
         .groupBy { it.directoryName }
         .filterValues { it.size > 1 }
      if (clashes.isNotEmpty()) {
         throw RdfImportException(
            "These packages would be written to the same directory, so rename one of each in the profile:\n" +
               clashes.entries.sortedBy { it.key }.joinToString("\n") { (directory, clashing) ->
                  " - ${clashing.joinToString(" and ") { it.name }} (both $directory)"
               }
         )
      }
   }

   /**
    * The package holding the RDF annotation declarations.  Every generated package depends on it, so the declarations
    * are only compiled once when several packages are loaded together.
    */
   fun annotationsPackage(): GeneratedPackage = GeneratedPackage(
      name = profile.annotationsPackage,
      version = RdfAnnotations.VERSION,
      ontologies = emptyList(),
      dependencies = emptyMap(),
      sources = mapOf("${RdfAnnotations.NAMESPACE}.taxi" to RdfAnnotations.taxi + "\n")
   )

   /**
    * One source file per namespace, with the imports it needs written at the top.
    */
   private fun sourcesByNamespace(types: List<Type>, relationships: List<Relationship>, schemaWriter: SchemaWriter): Map<String, String> {
      val namespaces = (types.map { it.toQualifiedName().namespace } + relationships.map { it.toQualifiedName().namespace }).distinct().sorted()
      return namespaces.associate { namespace ->
         val document = TaxiDocument(
            types.filter { it.toQualifiedName().namespace == namespace }.toCollection(LinkedHashSet()),
            emptySet(),
            relationships = relationships.filter { it.toQualifiedName().namespace == namespace }.toCollection(LinkedHashSet())
         )
         val source = schemaWriter.generateSchemas(listOf(document), SchemaWriter.ImportLocation.WriteImportsInline)
            .joinToString("\n\n") + "\n"
         "$namespace.taxi" to source
      }
   }

   /**
    * The qualified names of the declarations a declaration refers to.
    */
   private fun referencedNames(type: Type): List<String> = when (type) {
      is Concept -> type.inheritsFrom.map { it.qualifiedName } +
         type.members.map { Arrays.unwrapPossibleArrayType(it.type).qualifiedName } +
         type.restrictions.flatMap { listOf(it.relationship.qualifiedName, Arrays.unwrapPossibleArrayType(it.targetType).qualifiedName) }
      is ObjectType -> type.inheritsFrom.map { it.qualifiedName }
      else -> emptyList()
   }

   private fun referencedNames(relationship: Relationship): List<String> =
      listOfNotNull(relationship.source?.qualifiedName, relationship.target?.let { Arrays.unwrapPossibleArrayType(it).qualifiedName })

   /**
    * Reports each group of packages that depend on each other, directly or through other packages in the group, once.
    * Listing every separate cycle instead would grow combinatorially: FIBO has thousands.
    */
   private fun reportCycles(packages: List<GeneratedPackage>) {
      val dependencies = packages.associate { it.name to it.dependencies.keys }
      fun reachableFrom(start: String): Set<String> {
         val seen = mutableSetOf<String>()
         val pending = ArrayDeque(dependencies[start].orEmpty())
         while (pending.isNotEmpty()) {
            val next = pending.removeFirst()
            if (seen.add(next)) pending.addAll(dependencies[next].orEmpty())
         }
         return seen
      }
      val reachable = dependencies.keys.associateWith { reachableFrom(it) }
      // Two packages are in the same cycle when each can reach the other
      dependencies.keys
         .map { name -> reachable.getValue(name).filter { other -> other == name || name in reachable[other].orEmpty() }.sorted() }
         .filter { it.size > 1 }
         .distinct()
         .sortedBy { it.first() }
         .forEach { group ->
            report.add(ReportCode.PACKAGE_CYCLE, group, detail = "these ${group.size} packages depend on each other")
         }
   }
}

private fun org.eclipse.rdf4j.model.Model.valueFactory() = org.eclipse.rdf4j.model.impl.SimpleValueFactory.getInstance()
