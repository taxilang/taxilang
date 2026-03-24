import java.nio.file.Files
import java.nio.file.Path

def generatedDir = new File(basedir, "target/generated-sources/taxi/com/example/airline")

// ── Helper ────────────────────────────────────────────────────────────────────

def assertFileContains(File file, String fragment) {
   assert file.exists() : "Expected file does not exist: $file"
   def text = file.text
   assert text.contains(fragment) :
      "Expected '$fragment' in ${file.name}.\nActual content:\n$text"
}

def assertFileNotContains(File file, String fragment) {
   assert file.exists() : "Expected file does not exist: $file"
   def text = file.text
   assert !text.contains(fragment) :
      "Did not expect '$fragment' in ${file.name}.\nActual content:\n$text"
}

// ── Model type ────────────────────────────────────────────────────────────────

def flightModel = new File(generatedDir, "Flight.java")
assert flightModel.exists() : "Flight.java model class was not generated"

// ── Unary find query ──────────────────────────────────────────────────────────
// find { Flight } → implements UnaryTaxiQlQuery<Flight>

def findFlightQuery = new File(generatedDir, "FindFlightQuery.java")
assertFileContains(findFlightQuery, "implements UnaryTaxiQlQuery<Flight>")
assertFileContains(findFlightQuery, "TypeReference<Flight> getResponseType()")
assertFileContains(findFlightQuery, "return new TypeReference<Flight>() {}")
assertFileNotContains(findFlightQuery, "StreamableTaxiQlQuery")
// getTaxiQl() must use a Java text block
assertFileContains(findFlightQuery, "getTaxiQl()")
assertFileContains(findFlightQuery, '"""')
assertFileContains(findFlightQuery, "FindFlight")

// ── Array find query ──────────────────────────────────────────────────────────
// find { Flight[] } → implements UnaryTaxiQlQuery<List<Flight>>, StreamableTaxiQlQuery<Flight>

def findAllFlightsQuery = new File(generatedDir, "FindAllFlightsQuery.java")
assertFileContains(findAllFlightsQuery, "UnaryTaxiQlQuery<List<Flight>>")
assertFileContains(findAllFlightsQuery, "StreamableTaxiQlQuery<Flight>")
assertFileContains(findAllFlightsQuery, "TypeReference<List<Flight>> getResponseType()")
assertFileContains(findAllFlightsQuery, "return new TypeReference<List<Flight>>() {}")
assertFileContains(findAllFlightsQuery, "TypeReference<Flight> getStreamType()")
assertFileContains(findAllFlightsQuery, "return new TypeReference<Flight>() {}")

// ── Streaming query ───────────────────────────────────────────────────────────
// stream { Flight } → implements StreamableTaxiQlQuery<Flight> (NOT <Stream>)

def streamFlightsQuery = new File(generatedDir, "StreamFlightsQuery.java")
assertFileContains(streamFlightsQuery, "implements StreamableTaxiQlQuery<Flight>")
assertFileContains(streamFlightsQuery, "TypeReference<Flight> getStreamType()")
assertFileContains(streamFlightsQuery, "return new TypeReference<Flight>() {}")
assertFileNotContains(streamFlightsQuery, "UnaryTaxiQlQuery")
// Regression: stream { Flight } must NOT generate StreamableTaxiQlQuery<Stream>
assertFileNotContains(streamFlightsQuery, "StreamableTaxiQlQuery<Stream>")

println "verify.groovy: all assertions passed"
return true
