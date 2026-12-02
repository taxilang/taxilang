package lang.taxi.packages

/**
 * A repository that packages are read from (a `repositories` entry in taxi.conf),
 * or published to (`publishToRepository`).
 */
data class Repository(
   val url: String,
   val name: String? = null,
   /**
    * The kind of repository. `taxihub` is the only type supported.
    */
   val type: String = "taxihub",
   // Settings that are specific to a type of repository.
   // note : Typing this as Map<String,Any> causes deserialization issues,
   // which I haven't investigated.  Will revisit this if/when  <String,String>
   // becomes a problem
   val settings: Map<String, String> = emptyMap()
)
