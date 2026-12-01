package lang.taxi.packages

/**
 * A `credentials` entry in taxi.conf: the token used to publish to the repository named [repositoryName]
 * (the `name` of `publishToRepository`). It normally lives in `~/.taxi/taxi.conf`, so it stays out of
 * the project's repository.
 *
 * ```
 * credentials: [
 *    { repositoryName: "taxihub", token: "thp_…" }
 * ]
 * ```
 */
data class Credentials(val repositoryName: String, val token: String) {
   /** Leaves the token out, so it can't end up in a log. */
   override fun toString(): String = "Credentials(repositoryName=$repositoryName, token=****)"
}
