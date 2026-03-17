package lang.taxilang.maven

import com.google.common.io.Resources
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldHaveSize
import org.eclipse.aether.RepositorySystem
import org.eclipse.aether.RepositorySystemSession
import org.taxilang.packagemanager.RepositorySystemProvider
import org.taxilang.packagemanager.transports.TaxiFileSystemTransportFactory
import kotlin.io.path.toPath

class TaxiMavenProjectBuilderTest : DescribeSpec({

   describe("Maven Taxi project builder") {
      it("finds and returns the queries") {
        val builder = taxiMavenProjectBuilder("basic-query/taxi.conf")
         val (schema, queries) = builder.loadSchemaAndQueriesInSourceRoot()
         queries.shouldHaveSize(3)
      }
   }
})

fun taxiMavenProjectBuilder(pathToTaxiConf: String): TaxiMavenProjectBuilder {
   val path = Resources.getResource(pathToTaxiConf)
      .toURI().toPath()

   return TaxiMavenProjectBuilder(path)
}

