package org.taxilang.codegen.maven

import org.apache.maven.plugin.AbstractMojo
import org.apache.maven.plugins.annotations.LifecyclePhase
import org.apache.maven.plugins.annotations.Mojo
import org.apache.maven.plugins.annotations.Parameter
import org.apache.maven.project.MavenProject

@Mojo(name = "generate", defaultPhase = LifecyclePhase.GENERATE_SOURCES)
class TaxiQlMavenPlugin : AbstractMojo(){
   @Parameter(defaultValue = "\${project}", required = true, readonly = true)
   private lateinit var project: MavenProject

   @Parameter(defaultValue = "\${project.basedir}/src/main/taxi/**/*.taxi")
   private lateinit var filePattern: String

   override fun execute() {
      TODO("Not yet implemented")
   }

}
