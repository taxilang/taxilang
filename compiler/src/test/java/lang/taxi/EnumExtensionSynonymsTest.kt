package lang.taxi

import com.winterbe.expekt.should
import org.antlr.v4.runtime.CharStreams
import org.junit.jupiter.api.Test

/**
 * Synonyms declared on enum values inside an `enum extension` should behave
 * exactly like synonyms declared inline on the enum itself.
 */
class EnumExtensionSynonymsTest {

   private val iso = """
      namespace iso.instruments {
         enum SecurityType { EQUITY, BOND }
      }
   """.trimIndent()

   private val fibo = """
      namespace fibo.instruments {
         enum AssetClass { EQUITY, CASH, FIXED_INCOME }
      }
   """.trimIndent()

   private fun compile(vararg sources: String): TaxiDocument {
      return Compiler(sources.mapIndexed { idx, src -> CharStreams.fromString(src, "source$idx.taxi") }).compile()
   }

   private fun compiler(vararg sources: String): Compiler {
      return Compiler(sources.mapIndexed { idx, src -> CharStreams.fromString(src, "source$idx.taxi") })
   }

   @Test
   fun `synonym declared in an enum extension is applied in both directions`() {
      val doc = compile(
         iso, fibo,
         """
         import iso.instruments.SecurityType
         enum extension SecurityType {
            EQUITY synonym of fibo.instruments.AssetClass.EQUITY
         }
         """.trimIndent()
      )
      doc.enumType("iso.instruments.SecurityType").value("EQUITY").synonyms.should.equal(listOf("fibo.instruments.AssetClass.EQUITY"))
      doc.enumType("fibo.instruments.AssetClass").value("EQUITY").synonyms.should.equal(listOf("iso.instruments.SecurityType.EQUITY"))
      doc.enumType("iso.instruments.SecurityType").value("BOND").synonyms.should.be.empty
   }

   @Test
   fun `list of synonyms can be declared in an enum extension`() {
      val doc = compile(
         iso, fibo,
         """
         import iso.instruments.SecurityType
         enum Legacy { STOCK, BONDS }
         enum extension SecurityType {
            EQUITY synonym of [fibo.instruments.AssetClass.EQUITY, Legacy.STOCK],
            BOND synonym of [fibo.instruments.AssetClass.FIXED_INCOME, Legacy.BONDS]
         }
         """.trimIndent()
      )
      doc.enumType("iso.instruments.SecurityType").value("EQUITY").synonyms.should.contain.elements(
         "fibo.instruments.AssetClass.EQUITY", "Legacy.STOCK"
      )
      doc.enumType("iso.instruments.SecurityType").value("BOND").synonyms.should.contain.elements(
         "fibo.instruments.AssetClass.FIXED_INCOME", "Legacy.BONDS"
      )
      // transitive through the extended value
      doc.enumType("Legacy").value("STOCK").synonyms.should.contain.elements(
         "iso.instruments.SecurityType.EQUITY", "fibo.instruments.AssetClass.EQUITY"
      )
      doc.enumType("fibo.instruments.AssetClass").value("FIXED_INCOME").synonyms.should.contain.elements(
         "iso.instruments.SecurityType.BOND", "Legacy.BONDS"
      )
   }

   @Test
   fun `synonyms declared in an extension chain through inline synonyms`() {
      val doc = compile(
         iso, fibo,
         """
         import iso.instruments.SecurityType
         enum Legacy {
            STOCK synonym of fibo.instruments.AssetClass.EQUITY
         }
         enum extension SecurityType {
            EQUITY synonym of fibo.instruments.AssetClass.EQUITY
         }
         """.trimIndent()
      )
      doc.enumType("iso.instruments.SecurityType").value("EQUITY").synonyms.should.contain.elements(
         "fibo.instruments.AssetClass.EQUITY", "Legacy.STOCK"
      )
      doc.enumType("Legacy").value("STOCK").synonyms.should.contain.elements(
         "fibo.instruments.AssetClass.EQUITY", "iso.instruments.SecurityType.EQUITY"
      )
      doc.enumType("fibo.instruments.AssetClass").value("EQUITY").synonyms.should.contain.elements(
         "Legacy.STOCK", "iso.instruments.SecurityType.EQUITY"
      )
   }

   @Test
   fun `extension with synonyms in a separate source and namespace using imports`() {
      val bridge = """
         import iso.instruments.SecurityType
         import fibo.instruments.AssetClass

         namespace bridge

         enum extension SecurityType {
            EQUITY synonym of AssetClass.EQUITY
         }
      """.trimIndent()
      val doc = compile(iso, fibo, bridge)
      doc.enumType("iso.instruments.SecurityType").value("EQUITY").synonyms.should.equal(listOf("fibo.instruments.AssetClass.EQUITY"))
      doc.enumType("fibo.instruments.AssetClass").value("EQUITY").synonyms.should.equal(listOf("iso.instruments.SecurityType.EQUITY"))
   }

   @Test
   fun `extension with synonyms compiled against imported documents`() {
      val docA = Compiler(iso, "iso.taxi").compile()
      val docB = Compiler(fibo, "fibo.taxi").compile()
      val bridge = """
         import iso.instruments.SecurityType
         import fibo.instruments.AssetClass

         namespace bridge

         enum extension SecurityType {
            EQUITY synonym of AssetClass.EQUITY
         }
      """.trimIndent()
      val docC = Compiler(bridge, "bridge.taxi", importSources = listOf(docA, docB)).compile()
      docC.enumType("iso.instruments.SecurityType").value("EQUITY").synonyms.should.equal(listOf("fibo.instruments.AssetClass.EQUITY"))
      docC.enumType("fibo.instruments.AssetClass").value("EQUITY").synonyms.should.equal(listOf("iso.instruments.SecurityType.EQUITY"))
   }

   @Test
   fun `error when an extension synonym references an unknown enum`() {
      val errors = compiler(
         iso,
         """
         import iso.instruments.SecurityType
         enum extension SecurityType {
            EQUITY synonym of DoesNotExist.EQUITY
         }
         """.trimIndent()
      ).validate()
      errors.shouldContainMessage(Errors.unresolvedTypeMessage("DoesNotExist.EQUITY"))
   }

   @Test
   fun `error when an extension synonym references an unknown value`() {
      val errors = compiler(
         iso, fibo,
         """
         import iso.instruments.SecurityType
         enum extension SecurityType {
            EQUITY synonym of fibo.instruments.AssetClass.SHARES
         }
         """.trimIndent()
      ).validate()
      errors.shouldContainMessage("SHARES is not defined on type fibo.instruments.AssetClass")
   }

   @Test
   fun `synonym to itself in an extension is ignored`() {
      val doc = compile(
         iso,
         """
         import iso.instruments.SecurityType
         enum extension SecurityType {
            EQUITY synonym of iso.instruments.SecurityType.EQUITY
         }
         """.trimIndent()
      )
      // Matches the behaviour for an inline synonym to itself
      val inline = compile(
         """
         namespace iso.instruments {
            enum SecurityType { EQUITY synonym of iso.instruments.SecurityType.EQUITY, BOND }
         }
         """.trimIndent()
      )
      doc.enumType("iso.instruments.SecurityType").value("EQUITY").synonyms.should.equal(
         inline.enumType("iso.instruments.SecurityType").value("EQUITY").synonyms
      )
   }

   @Test
   fun `extension adding a new member with a synonym is still rejected`() {
      val errors = compiler(
         iso, fibo,
         """
         import iso.instruments.SecurityType
         enum extension SecurityType {
            CASH synonym of fibo.instruments.AssetClass.CASH
         }
         """.trimIndent()
      ).validate()
      errors.shouldContainMessage("Cannot modify the members in an enum.  An extension attempted to add a new members CASH")
      errors.size.should.equal(1)
   }

   @Test
   fun `extension adding only docs and annotations is unaffected`() {
      val doc = compile(
         iso,
         """
         import iso.instruments.SecurityType
         annotation Indexed
         enum extension SecurityType {
            [[ Shares ]]
            @Indexed
            EQUITY
         }
         """.trimIndent()
      )
      val equity = doc.enumType("iso.instruments.SecurityType").value("EQUITY")
      equity.synonyms.should.be.empty
      equity.typeDoc.should.equal("Shares")
      equity.annotations.size.should.equal(1)
   }
}
