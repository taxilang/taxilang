# taxi/rdf

The annotations on the Taxi that Taxi converts from RDF and OWL files: `@Iri`, `@OwlStatement` and
`@Deprecated`, in the `lang.taxi.formats.rdf` namespace.

A project that names RDF files under `@taxi/rdf` in its `additionalSources` depends on this package, in its
`taxi.conf`:

```hocon
dependencies: {
   "taxi/rdf": "0.1.0"
}
```

Any version works.

## Getting it

The package isn't published yet. Install it into your local repository (`~/.taxi/repository`) from this
directory:

```bash
taxi install
```
