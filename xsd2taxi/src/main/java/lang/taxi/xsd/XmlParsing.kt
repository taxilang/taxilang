package lang.taxi.xsd

import javax.xml.parsers.SAXParserFactory

/**
 * Parser features, each turned off, that stop an XML file reading other files or URLs through its DOCTYPE: external
 * entities and external DTDs. An entity that would be read is left out. Schemas a file imports or includes
 * (`xs:import`, `xs:include`) aren't affected.
 */
val EXTERNAL_ENTITY_FEATURES = listOf(
   "http://xml.org/sax/features/external-general-entities",
   "http://xml.org/sax/features/external-parameter-entities",
   "http://apache.org/xml/features/nonvalidating/load-external-dtd",
)

/**
 * A SAX parser factory for reading XSDs, which doesn't read other files or URLs through a DOCTYPE
 * (see [EXTERNAL_ENTITY_FEATURES]).
 */
fun xsdParserFactory(): SAXParserFactory = SAXParserFactory.newDefaultInstance().apply {
   EXTERNAL_ENTITY_FEATURES.forEach { setFeature(it, false) }
}
