package org.taxilang.packagemanager.layout

import lang.taxi.packages.TaxiProjectLoader
import lang.taxi.utils.log
import org.eclipse.aether.RepositorySystemSession
import org.eclipse.aether.artifact.Artifact
import org.eclipse.aether.artifact.DefaultArtifact
import org.eclipse.aether.impl.ArtifactDescriptorReader
import org.eclipse.aether.impl.ArtifactResolver
import org.eclipse.aether.impl.VersionResolver
import org.eclipse.aether.resolution.ArtifactDescriptorException
import org.eclipse.aether.resolution.ArtifactDescriptorPolicy
import org.eclipse.aether.resolution.ArtifactDescriptorPolicyRequest
import org.eclipse.aether.resolution.ArtifactDescriptorRequest
import org.eclipse.aether.resolution.ArtifactDescriptorResult
import org.eclipse.aether.resolution.ArtifactRequest
import org.eclipse.aether.resolution.ArtifactResolutionException
import org.taxilang.packagemanager.WorkspaceProjects
import org.taxilang.packagemanager.asDependency
import org.taxilang.packagemanager.asRemoteRepository

// This class is modelled heavily from maven's DefaultArtifactDescriptorReader
class TaxiDescriptorReader(
   private val artifactResolver: ArtifactResolver,
   private val  versionResolver: VersionResolver,
) : ArtifactDescriptorReader {
   override fun readArtifactDescriptor(
      session: RepositorySystemSession,
      request: ArtifactDescriptorRequest
   ): ArtifactDescriptorResult {
      val result = ArtifactDescriptorResult(request)
      return loadTaxiConf(
         session, request, result
      )
   }


   private fun loadTaxiConf(
      session: RepositorySystemSession,
      request: ArtifactDescriptorRequest,
      result: ArtifactDescriptorResult
   ): ArtifactDescriptorResult {
      val artifact = DefaultArtifact(
         request.artifact.groupId,
         request.artifact.artifactId,
         request.artifact.classifier,
         "pom", // swapping this to taxi.conf happens in the TaxiFileSystemTransport
         request.artifact.version,
         request.artifact.properties,
         request.artifact.file
      )
      val resolveRequest = ArtifactRequest(
         artifact,
         request.repositories,
         request.requestContext
      )
      val policy = getPolicy(session, artifact, request)
      val workspaceProject = (session.workspaceReader as? WorkspaceProjects)?.find(request.artifact)
      val project = if (workspaceProject != null) {
         // A project in the workspace declares where its dependencies come from, as a pom does.
         // Repositories declared by downloaded packages aren't used.
         workspaceProject.repositories.forEach { result.addRepository(it.asRemoteRepository()) }
         workspaceProject
      } else {
         try {
            log().info("Attempting to resolve ${resolveRequest.artifact}")
            val resolveResult = artifactResolver.resolveArtifact(session, resolveRequest)
            TaxiProjectLoader(resolveResult.artifact.file.toPath()).load()
         } catch (e: ArtifactResolutionException) {
            if ((policy and ArtifactDescriptorPolicy.IGNORE_MISSING) != 0) {
               return result
            } else {
               throw (e)
            }
         } catch (e: Exception) {
            // The taxi.conf was found, but can't be read.
            if ((policy and ArtifactDescriptorPolicy.IGNORE_INVALID) != 0) {
               log().warn("The taxi.conf of ${request.artifact} is invalid: ${e::class.java.simpleName} - ${e.message}")
               result.addException(e)
               return result
            } else {
               throw ArtifactDescriptorException(result, "The taxi.conf of ${request.artifact} is invalid: ${e.message}", e)
            }
         }
      }
      project.dependencyPackages.forEach { packageIdentifier ->
         result.addDependency(packageIdentifier.asDependency())
      }
      return result
   }

   private fun getPolicy(session: RepositorySystemSession, a: Artifact, request: ArtifactDescriptorRequest): Int {
      val policy = session.artifactDescriptorPolicy ?: return ArtifactDescriptorPolicy.STRICT
      return policy.getPolicy(session, ArtifactDescriptorPolicyRequest(a, request.requestContext))
   }
}
