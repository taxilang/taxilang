package lang.taxi.cli.plugins

import com.typesafe.config.Config
import io.github.config4k.ClassContainer
import io.github.config4k.readers.SelectReader
import lang.taxi.cli.utils.log
import lang.taxi.plugins.Artifact
import lang.taxi.plugins.ArtifactId
import lang.taxi.plugins.ComponentProviderPlugin
import lang.taxi.plugins.Plugin
import lang.taxi.plugins.PluginWithConfig
import org.pf4j.DefaultPluginManager
import org.pf4j.PluginManager
import org.springframework.core.NativeDetector
import java.io.File
import kotlin.reflect.KClass
import kotlin.reflect.full.primaryConstructor

/**
 * This is the Taxi registry of plugins.
 * Responsible for importing and providing the requested plugins at launch time.
 *
 * Note - not to be confused with a PluginManager, which is an external tool, and used
 * as part of Taxi's plugin infrastructure.
 *
 * You should interact with this class, not the plugin manager.
 *
 * External plugins are jars loaded at runtime, which a native executable can't do. When running as a
 * native executable ([inNativeImage]), only the built-in plugins are available, and a project that
 * declares any other plugin fails with [ExternalPluginsNotSupportedException].
 */
class PluginRegistry(externalPluginProviders: List<ExternalPluginProvider> = emptyList(),
                     internalPlugins: List<InternalPlugin> = emptyList(),
                     requiredPlugins: Map<Artifact, Config> = emptyMap(),
                     val pluginManager: PluginManager = DefaultPluginManager(),
                     private val inNativeImage: Boolean = NativeDetector.inNativeImage()) {
    val artifacts: Set<Artifact>
    val plugins: List<Plugin>

    // The set of plugins that were explicitly declared.
    // Excludes any internal plugins that are loaded by default,
    // but weren't explicitly declared
    val declaredPlugins: List<Plugin>

    private val externalPluginProvider: CompositeExternalPluginProvider = CompositeExternalPluginProvider(externalPluginProviders)

    val pluginProvidedComponents: List<Any> by lazy {
        if (inNativeImage) {
            // Components come from external plugins, which aren't loaded in a native executable
            emptyList()
        } else {
            this.pluginManager.getExtensions(ComponentProviderPlugin::class.java)
                    .flatMap { it.comoponents }
        }
    }

    inline fun <reified T> getComponents(): List<T> {
        return this.pluginProvidedComponents
                .filterIsInstance<T>()
    }

    init {
        if (inNativeImage) {
            assertNoExternalPluginsRequired(requiredPlugins.keys, internalPlugins)
        }

        // A native executable can't load plugin jars, so there's no point downloading any
        val externalPluginLocations = if (inNativeImage) emptyMap() else externalPluginProvider.resolvePlugins(requiredPlugins.keys.toList())
        this.artifacts = externalPluginLocations.keys + internalPlugins.map { it.artifact }

        val externalPlugins = loadRemotePlugins(externalPluginLocations.values)
        this.plugins = externalPlugins + internalPlugins

        assertAllArtifactsSatisfied(requiredPlugins.keys)

        configurePlugins(requiredPlugins)
        log().debug("The following plugins have been loaded: ")
        this.artifacts.forEach { log().debug(it.getIdentifier()) }

        val requiredPluginIds = requiredPlugins.keys.map { it.id }
        declaredPlugins = this.plugins.filter { requiredPluginIds.contains(it.id) }
    }

    private fun configurePlugins(requiredPlugins: Map<Artifact, Config>) {
        this.plugins
                .filter { plugin -> requiredPlugins.keys.any { it.artifactId == plugin.id } }
                .filterIsInstance<PluginWithConfig<Any>>()
                .forEach { plugin ->
                    val pluginConfig = requiredPlugins.filterKeys { artifact -> artifact.artifactId == plugin.id }.values.first()
                    val pluginSupertype = plugin::class.supertypes.filter { it.classifier == PluginWithConfig::class }.first()
                    val configType = pluginSupertype.arguments[0].type!!.classifier as KClass<*>
                    warnAboutUnknownSettings(plugin.id, pluginConfig, configType)
                    val typedPluginConfig = SelectReader.extractWithoutPath(ClassContainer(configType), pluginConfig)
                    plugin.setConfig(typedPluginConfig)
                }
    }

    /**
     * Settings a plugin doesn't have are ignored when its config is read, so a misspelt setting would
     * otherwise go unnoticed.
     */
    private fun warnAboutUnknownSettings(pluginId: ArtifactId, pluginConfig: Config, configType: KClass<*>) {
        val knownSettings = configType.primaryConstructor?.parameters?.mapNotNull { it.name }?.toSet() ?: return
        val unknownSettings = pluginConfig.root().keys - knownSettings
        unknownSettings.sorted().forEach { setting ->
            log().warn("Plugin $pluginId has no setting called '$setting', so it's ignored. Its settings are: ${knownSettings.sorted().joinToString(", ")}")
        }
    }

    private fun loadRemotePlugins(remotePlugins: Iterable<File>): List<Plugin> {
        if (inNativeImage) {
            // The plugin manager loads jars at runtime, which a native executable can't do
            return emptyList()
        }
        remotePlugins.forEach {
            log().info("Loading plugin at ${it.toPath()}")
            pluginManager.loadPlugin(it.toPath())
        }
        pluginManager.startPlugins()
        return pluginManager.getExtensions(Plugin::class.java)
    }

    companion object {
        // For testing
        @JvmStatic
        fun empty(): PluginRegistry {
            return PluginRegistry(emptyList(), emptyList(), emptyMap(), DefaultPluginManager())
        }
    }

    private fun assertNoExternalPluginsRequired(requiredArtifacts: Iterable<Artifact>, internalPlugins: List<InternalPlugin>) {
        val externalArtifacts = requiredArtifacts.filterNot { requiredArtifact -> internalPlugins.any { it.artifact.satisfies(requiredArtifact) } }
        if (externalArtifacts.isNotEmpty()) {
            throw ExternalPluginsNotSupportedException(externalArtifacts)
        }
    }

    private fun assertAllArtifactsSatisfied(requiredArtifacts: Iterable<Artifact>) {
        val unsatisfiedArtifacts = requiredArtifacts.filterNot { requiredArtifact -> this.artifacts.any { it.satisfies(requiredArtifact) } }
        if (unsatisfiedArtifacts.isNotEmpty()) {
            throw IllegalStateException("The following plugins were not resolved: " + unsatisfiedArtifacts.joinToString(", "))
        }
    }

}

/**
 * Thrown when a project declares plugins that aren't built in to the CLI, and the CLI is running as a native executable,
 * which can't load plugin jars.
 */
class ExternalPluginsNotSupportedException(val artifacts: List<Artifact>) : RuntimeException(
    "This project's taxi.conf declares plugins that aren't built in to taxi: ${artifacts.joinToString(", ")}. " +
        "This copy of taxi is a native executable, which can't load plugins."
)
