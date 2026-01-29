We're working on building out VSCode notebook support for Taxi.

Get up to speed by reading language-server/vscode-extension/TODO.md

We're going to specifically work on building the stub designer.
There is an existing button in our notebook editor for designing stubs, but it has a placeholder implementation. Note: This actually needs to handle two things:
- Configuring stubs
- Configuring query parameters

In another of our apps - Taxi Playground - there is an existing implementation of this capability.

Taxi Playground is an Angular app that runs in the browser. we've decided that rather than re-use,
we'll re-implement, so as to more closely align with VSCode and the plugin architecture (rather than the web architecture).

Go an review the existing implementation to get familiar. Here's some paths that are good jumping off points.

- The angular app lives here: /home/martypitt/dev/vyne/orbital-ui. Playground (formerly known as Voyager -- some of that terminology remains in the codebase) is a module of the broader Orbital UI app.

- The query config panel (/home/martypitt/dev/vyne/orbital-ui/src/app/voyager/playground-query-panel) This is the top-level config panel we'll need to replicate inside our VSCode plugin, which supports configuring both stubs and query parameters.

The Angular app has a full JS/TS implementation of the taxi / orbital Schema object. At this stage, we're not going to port that into the VSCode plugin, which has more of a lightweight "TS" client, where the heavy lifting happens within the JVM plugin.

The actual server interaction for executing a query with stubs will follow the same signature as what's implemented in the playground.

Give the language server a dependency on taxi-playground in taxi-lang-server-standalone's pom.xml

```xml
      <dependency>
         <groupId>com.orbitalhq</groupId>
         <artifactId>taxi-playground</artifactId>
         <version>${project.version}</version>
      </dependency>
```

review the way that schema-server-core (also from orbital) is already imported, and follow the same pattern - specifically orbital.version for the version.
