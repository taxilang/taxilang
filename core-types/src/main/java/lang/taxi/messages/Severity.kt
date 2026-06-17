package lang.taxi.messages

enum class Severity(val label: String) {
   // List in order of severity
   DISABLED("Disabled"), // Turns off the error
   INFO("Info"),
   WARNING("Warning"),
   ERROR("Error");

}

