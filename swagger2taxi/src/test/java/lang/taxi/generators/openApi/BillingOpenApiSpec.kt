package lang.taxi.generators.openApi

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.dataformat.yaml.YAMLMapper
import org.intellij.lang.annotations.Language

/**
 * A small spec that exercises each place a generated member can come from: a component
 * model and its properties (one a `$ref`), path-level, operation-level and referenced
 * parameters, an inline request body, and scalar and model responses.
 */
object BillingOpenApiSpec {
   const val FILE_NAME = "billing.openapi.yaml"
   const val NAMESPACE = "vyne.openApi"

   const val DEBTOR = "$NAMESPACE.Debtor"
   const val DEBTORS_BY_CODE_SERVICE = "$NAMESPACE.DebtorsDebtorCodeService"
   const val DEBTORS_SERVICE = "$NAMESPACE.DebtorsService"
   const val CREATE_DEBTOR_BODY = "$NAMESPACE.AnonymousTypeCreateDebtorBody"

   @Language("yaml")
   val yaml = """
      openapi: "3.0.0"
      info:
        version: 1.0.0
        title: Billing
      servers:
        - url: http://billing.acme.com/api
      paths:
        /debtors/{debtorCode}:
          parameters:
            - name: debtorCode
              in: path
              required: true
              schema:
                type: string
          get:
            operationId: getDebtor
            parameters:
              - name: include-archived
                in: query
                schema:
                  type: boolean
              - ${'$'}ref: '#/components/parameters/Region'
            responses:
              '200':
                description: The debtor
                content:
                  application/json:
                    schema:
                      ${'$'}ref: '#/components/schemas/Debtor'
        /debtors:
          post:
            operationId: createDebtor
            requestBody:
              content:
                application/json:
                  schema:
                    type: object
                    properties:
                      legal_name:
                        type: string
            responses:
              '201':
                description: The new debtor's code
                content:
                  text/plain:
                    schema:
                      type: string
      components:
        parameters:
          Region:
            name: region
            in: query
            schema:
              type: string
        schemas:
          Debtor:
            type: object
            properties:
              debtor_code:
                type: string
              legal_name:
                type: string
                description: The registered name
              balance:
                type: number
                format: double
              address:
                ${'$'}ref: '#/components/schemas/Address'
          Address:
            type: object
            properties:
              street:
                type: string
   """.trimIndent()

   /** The same spec, declared as OpenAPI 3.1. Nothing in it is read differently under 3.1. */
   val yamlAsOpenApi31: String = yaml.replaceFirst("openapi: \"3.0.0\"", "openapi: \"3.1.0\"")

   /** The same spec, as JSON */
   val json: String = ObjectMapper().writerWithDefaultPrettyPrinter()
      .writeValueAsString(YAMLMapper().readTree(yaml))
}
