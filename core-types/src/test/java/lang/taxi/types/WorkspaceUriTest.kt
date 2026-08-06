package lang.taxi.types

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import lang.taxi.packages.PackageIdentifier

class WorkspaceUriTest : DescribeSpec({
   describe("workspaceUri") {
      it("should round-trip a workspace uri") {
         val workspaceUri = WorkspaceUri.toWorkspaceUri(PackageIdentifier.fromId("com.acme/foo/1.0.0"), "queries/foo.taxi")
         workspaceUri.shouldBe("workspace:/com.acme/foo/1.0.0/queries/foo.taxi")
         val (packageId, filename) = WorkspaceUri.splitWorkspaceUri(workspaceUri!!)
         packageId.id.shouldBe("com.acme/foo/1.0.0")
         filename.shouldBe("queries/foo.taxi")
      }
   }
})
