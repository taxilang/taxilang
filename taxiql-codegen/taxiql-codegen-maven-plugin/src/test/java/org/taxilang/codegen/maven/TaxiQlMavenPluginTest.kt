package org.taxilang.codegen.maven

import io.takari.maven.testing.TestMavenRuntime5
import io.takari.maven.testing.TestResources5
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension

class TaxiQlMavenPluginTest {

   @RegisterExtension
   val resource = TestResources5()

   @RegisterExtension
   val maven = TestMavenRuntime5()

   @Test
   fun test() {

   }
//      void test() throws Exception {
//         File basedir = resources.getBasedir("testproject");
//         maven.executeMojo(basedir, "mymojo", newParameter("name", "value");
//         assertFilesPresent(basedir, "target/output.txt");
//      }
}
