package org.schabi.newpipe.plugin

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.util.Log
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import com.grack.nanojson.JsonArray
import com.grack.nanojson.JsonObject
import com.grack.nanojson.JsonParser
import com.grack.nanojson.JsonWriter
import dalvik.system.DexClassLoader
import io.reactivex.rxjava3.core.Completable
import io.reactivex.rxjava3.schedulers.Schedulers
import okhttp3.Request
import org.schabi.newpipe.App
import org.schabi.newpipe.DownloaderImpl
import org.schabi.newpipe.R
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.StreamingService
import org.schabi.newpipe.extractor.plugin.PluginContext
import org.schabi.newpipe.extractor.plugin.PluginException
import org.schabi.newpipe.extractor.plugin.PluginLoader
import org.schabi.newpipe.extractor.plugin.PluginLogin
import org.schabi.newpipe.extractor.plugin.PluginManifest
import org.schabi.newpipe.extractor.plugin.PluginPackage
import org.schabi.newpipe.extractor.plugin.PluginPreferences
import org.schabi.newpipe.extractor.plugin.PluginRepository
import java.io.File
import java.io.IOException
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Installs, loads and removes external service plugins.
 *
 * Security model:
 * - Plugins are disabled until the user opts in ([isEnabled]), as required by F-Droid's
 *   inclusion policy for apps downloading executable code.
 * - Packages are verified against the sha256 and Ed25519 signature published by the
 *   repository. The public key is pinned on first install; updates signed with another key
 *   are rejected.
 * - Plugins run in-process with the app's permissions. Verification proves origin, not
 *   good behaviour, which is why only trusted repositories should be added.
 *
 * Loading happens once per process in [loadInstalledPlugins]; install, update and removal
 * take effect after an app restart because a class loader cannot be unloaded.
 */
object PluginManager {
    private const val TAG = "PluginManager"
    private const val STATE_FILE = "plugins"
    private const val KEY_INSTALLED = "installed"
    private const val KEY_REPOSITORIES = "repositories"
    private const val KEY_REVOKED = "revoked"
    private const val MAX_PACKAGE_SIZE = 32L * 1024 * 1024

    /** Classes looked up while blaming a plugin for a failure, a crash log can be long. */
    private const val MAX_BLAME_CANDIDATES = 200

    /** `at some.package.Class.method(...)` in a stack trace. */
    private val FRAME_CLASS =
        Regex("""(?m)^\s*at ([A-Za-z0-9_.$]+)\.[A-Za-z0-9_$<>]+\(""")

    /** The exception type of a stack trace header, which a plugin may define itself. */
    private val THROWN_CLASS =
        Regex("""(?m)^(?:Caused by: |Suppressed: )?([A-Za-z][A-Za-z0-9_.$]*\.[A-Za-z0-9_$]+)(?::|\s*$)""")

    private val GITHUB_HOSTS = setOf("github.com", "raw.githubusercontent.com")

    /** Official repository, always listed while plugins are enabled and not removable. */
    const val BUILTIN_REPOSITORY =
        "https://github.com/InfinityLoop1308/PipePipe-builtin-plugins/releases/download/repo/index.json"

    /** Community repository, offered as a one-tap addition in the plugin settings. */
    const val AWESOME_REPOSITORY =
        "https://raw.githubusercontent.com/InfinityLoop1308/awesome-pipepipe-plugins/main/index.json"

    data class InstalledPlugin(
        val pluginId: String,
        val name: String,
        val versionCode: Int,
        val versionName: String,
        val publicKey: String,
        val repositoryUrl: String,
        val fileName: String,
        /** Empty for plugins installed before authors were declared. */
        val author: String = "",
        val serviceId: Int? = null,
        /** Expected SHA-256 hex digest verified before DexClassLoader execution. */
        val sha256: String = "",
    )

    /** Plugins loaded in this process, by service id. */
    private val loaded = ConcurrentHashMap<Int, PluginManifest>()

    /** Decoded icons of the loaded plugins, by service id. */
    private val icons = ConcurrentHashMap<Int, Bitmap>()

    /** Class loaders of the plugins loaded in this process, with the plugin they belong to. */
    private val classLoaders = CopyOnWriteArrayList<Pair<PluginManifest, ClassLoader>>()

    /** Load errors of this process, by plugin id. */
    private val loadErrors = ConcurrentHashMap<String, String>()

    private fun appContext(): Context = App.getApp()

    private fun state(context: Context): SharedPreferences =
        context.getSharedPreferences(STATE_FILE, Context.MODE_PRIVATE)

    private fun pluginDir(context: Context) = File(context.filesDir, "plugins")

    private fun codeCacheDir(context: Context, pluginId: String) =
        File(context.codeCacheDir, "plugins/$pluginId")

    @JvmStatic
    fun isEnabled(context: Context): Boolean =
        PreferenceManager.getDefaultSharedPreferences(context)
            .getBoolean(context.getString(R.string.plugins_enabled_key), false)

    @JvmStatic
    fun setEnabled(context: Context, enabled: Boolean) {
        PreferenceManager.getDefaultSharedPreferences(context).edit {
            putBoolean(context.getString(R.string.plugins_enabled_key), enabled)
        }
    }

    // ---- Persisted state ----

    @Synchronized
    fun getInstalled(context: Context = appContext()): List<InstalledPlugin> {
        val json = state(context).getString(KEY_INSTALLED, null) ?: return emptyList()
        return runCatching {
            val array = JsonParser.array().from(json)
            (0 until array.size).map { i ->
                val o = array.getObject(i)
                InstalledPlugin(
                    o.getString("pluginId"), o.getString("name"), o.getInt("versionCode"),
                    o.getString("versionName"), o.getString("publicKey"),
                    o.getString("repositoryUrl"), o.getString("fileName"),
                    o.getString("author", ""),
                    if (o.has("serviceId")) o.getInt("serviceId") else null,
                    o.getString("sha256", ""),
                )
            }
        }.getOrElse {
            Log.e(TAG, "Corrupted plugin state", it)
            emptyList()
        }
    }

    @Synchronized
    private fun saveInstalled(context: Context, plugins: List<InstalledPlugin>) {
        val array = JsonArray()
        plugins.forEach {
            array.add(
                JsonObject().apply {
                    put("pluginId", it.pluginId)
                    put("name", it.name)
                    put("versionCode", it.versionCode)
                    put("versionName", it.versionName)
                    put("publicKey", it.publicKey)
                    put("repositoryUrl", it.repositoryUrl)
                    put("fileName", it.fileName)
                    put("author", it.author)
                    it.serviceId?.let { id -> put("serviceId", id) }
                    if (it.sha256.isNotEmpty()) put("sha256", it.sha256)
                }
            )
        }
        // commit: the state must be on disk before the app restarts
        state(context).edit(commit = true) { putString(KEY_INSTALLED, JsonWriter.string(array)) }
    }

    /**
     * Service ids are stored in the database (subscriptions, history, playlists), so they
     * are independent of repository and signer and are the same on every device: ex built-in
     * services keep their legacy id, the others get a hash of the plugin id above
     * [ServiceList.FIRST_DYNAMIC_PLUGIN_ID].
     */
    @JvmStatic
    fun serviceIdFor(manifest: PluginManifest): Int {
        val legacy = manifest.legacyServiceId
        if (legacy != -1) {
            if (legacy !in 1..4) throw PluginException("Invalid legacyServiceId: $legacy")
            return legacy
        }
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(manifest.pluginId.toByteArray(Charsets.UTF_8))
        val hash = ((digest[0].toInt() and 0x7F) shl 24) or
            ((digest[1].toInt() and 0xFF) shl 16) or
            ((digest[2].toInt() and 0xFF) shl 8) or
            (digest[3].toInt() and 0xFF)
        val range = Int.MAX_VALUE - ServiceList.FIRST_DYNAMIC_PLUGIN_ID
        return ServiceList.FIRST_DYNAMIC_PLUGIN_ID + hash % range
    }

    /** The built-in repository followed by the ones added by the user. */
    @JvmStatic
    fun getRepositories(context: Context): List<String> =
        (listOf(BUILTIN_REPOSITORY) + getUserRepositories(context)).distinct()

    private fun getUserRepositories(context: Context): List<String> {
        val stored = state(context).getString(KEY_REPOSITORIES, null)
            ?: return emptyList()
        return runCatching {
            val array = JsonParser.array().from(stored)
            (0 until array.size).map { array.getString(it) }
        }.getOrDefault(emptyList())
    }

    private fun requireHttpsUrl(url: String): String {
        val trimmed = url.trim()
        val parsed = runCatching { URI(trimmed) }.getOrNull()
        if (parsed == null || !"https".equals(parsed.scheme, ignoreCase = true) || parsed.host.isNullOrBlank()) {
            throw PluginException("Only HTTPS URLs are allowed for plugin repositories and packages")
        }
        return trimmed
    }

    private fun resolvePluginFile(context: Context, fileName: String): File {
        if (fileName.isBlank() || fileName.contains('/') || fileName.contains('\\') || fileName.contains("..")) {
            throw PluginException("Invalid plugin filename")
        }
        val baseDir = pluginDir(context).canonicalFile
        val target = File(baseDir, fileName).canonicalFile
        if (target.parentFile != baseDir) {
            throw PluginException("Plugin path escapes plugin directory")
        }
        return target
    }

    private fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(8192)
            while (true) {
                val read = input.read(buf)
                if (read < 0) break
                digest.update(buf, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    @JvmStatic
    fun addRepository(context: Context, url: String) {
        val safeUrl = requireHttpsUrl(url)
        val list = getUserRepositories(context).toMutableList()
        if (safeUrl != BUILTIN_REPOSITORY && safeUrl !in list) {
            list.add(safeUrl)
            state(context).edit { putString(KEY_REPOSITORIES, JsonWriter.string(JsonArray(list))) }
        }
    }

    @JvmStatic
    fun removeRepository(context: Context, url: String) {
        if (url == BUILTIN_REPOSITORY) {
            return
        }
        val list = getUserRepositories(context).filter { it != url }
        state(context).edit { putString(KEY_REPOSITORIES, JsonWriter.string(JsonArray(list))) }
    }

    // ---- Loading ----

    /**
     * Load all installed plugins and register their services, if any. Called once from [App.onCreate],
     * before anything reads the service list. Never throws: a broken plugin is skipped.
     */
    @JvmStatic
    fun loadInstalledPlugins(context: Context) {
        if (!isEnabled(context)) {
            return
        }
        migrateLegacySettings(context)
        for (plugin in getInstalled(context)) {
            try {
                load(context, plugin)
            } catch (e: Throwable) {
                // plugins are untrusted, also catch errors such as LinkageError
                Log.e(TAG, "Failed to load plugin ${plugin.pluginId}", e)
                loadErrors[plugin.pluginId] = e.message ?: e.javaClass.simpleName
            }
        }
        PluginThemeLoader.load(context, loaded)
        refreshRevocations(context)
    }

    private fun load(context: Context, plugin: InstalledPlugin) {
        val file = resolvePluginFile(context, plugin.fileName)
        if (!file.isFile) {
            throw PluginException("Package file missing")
        }
        if (plugin.sha256.isNotEmpty() && !sha256Hex(file).equals(plugin.sha256, ignoreCase = true)) {
            throw PluginException("Plugin package integrity check failed")
        }
        if (file.canWrite()) {
            file.setWritable(false, false)
        }
        val manifest = PluginPackage.readManifest(file)
        if (manifest.pluginId != plugin.pluginId) {
            throw PluginException("Package does not match installed plugin")
        }
        revocationFor(context, plugin.repositoryUrl, plugin.pluginId, manifest.versionCode)?.let {
            throw PluginException(revokedMessage(context, it))
        }
        val serviceId = serviceIdFor(manifest)
        if (plugin.serviceId != null && plugin.serviceId != serviceId) {
            throw PluginException("Installed service ID does not match package")
        }
        loaded[serviceId]?.let {
            throw PluginException("Service id $serviceId is already used by ${it.pluginId}")
        }
        val optimizedDir = codeCacheDir(context, plugin.pluginId).apply { mkdirs() }
        val classLoader = DexClassLoader(
            file.absolutePath, optimizedDir.absolutePath, null, PluginManager::class.java.classLoader
        )
        val prefs = AndroidPluginPreferences(context, manifest.pluginId, manifest.settings)
        val service = PluginLoader.loadPlugin(
            classLoader, manifest, serviceId,
            object : PluginContext {
                override fun getPluginId(): String = manifest.pluginId
                override fun getPreferences(): PluginPreferences = prefs
                override fun getApplication() = context.applicationContext
            }
        )
        if (service != null) ServiceList.register(service)
        loaded[serviceId] = manifest
        loadIcon(file, manifest, serviceId)
        classLoaders.add(manifest to classLoader)
        Log.i(TAG, "Loaded plugin ${manifest.pluginId} ${manifest.versionName} as $serviceId")
    }

    /** A broken icon must not keep the plugin from working, the default icon is used then. */
    private fun loadIcon(file: File, manifest: PluginManifest, serviceId: Int) {
        try {
            val bytes = PluginPackage.readIcon(file, manifest) ?: return
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            val max = PluginManifest.ICON_MAX_DIMENSION
            if (bounds.outWidth !in 1..max || bounds.outHeight !in 1..max) {
                throw PluginException("Icon must be at most ${max}x$max")
            }
            val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                ?: throw PluginException("Icon cannot be decoded")
            icons[serviceId] = bitmap
        } catch (e: Exception) {
            Log.w(TAG, "Ignoring icon of ${manifest.pluginId}", e)
        }
    }

    /**
     * @return the icon a plugin ships, or null if the service is not a plugin or has none
     */
    @JvmStatic
    fun getIcon(context: Context, serviceId: Int): Drawable? =
        // a new drawable per call: drawables are tinted by their users
        icons[serviceId]?.let { BitmapDrawable(context.resources, it) }

    @JvmStatic
    fun getLoadedManifest(serviceId: Int): PluginManifest? = loaded[serviceId]

    fun getLoadedManifests(): List<PluginManifest> = loaded.values.toList()

    /** Apply account settings through the same service API used by built-in services. */
    @JvmStatic
    fun initAccount(context: Context, serviceId: Int) {
        val manifest = loaded[serviceId] ?: return
        val login = manifest.login ?: return
        val service = ServiceList.all().firstOrNull { it.serviceId == serviceId } ?: return
        val prefs = context.getSharedPreferences(
            AndroidPluginPreferences.fileName(manifest.pluginId), Context.MODE_PRIVATE
        )
        service.tokens = prefs.getString(
            if (login.type == PluginLogin.Type.COOKIE &&
                prefs.getBoolean(PluginLogin.OVERRIDE_ENABLED_KEY, false)
            ) {
                PluginLogin.OVERRIDE_VALUE_KEY
            } else {
                login.key
            }, null
        )
        val available = login.functions.map { it.value }.toSet()
        if (available.isNotEmpty()) {
            service.cookieFunctions = prefs.getStringSet(PluginLogin.FUNCTIONS_KEY, available)
                .orEmpty().intersect(available)
        }
    }

    /** The assigned numeric id exists even for extensions without a service. */
    fun getServiceIdByPluginId(pluginId: String): Int? =
        loaded.entries.firstOrNull { it.value.pluginId == pluginId }?.key

    /**
     * The selected PeerTube instance used to be an app preference. Copy it into the
     * PeerTube plugin's settings once, so that users keep their instance.
     */
    private fun migrateLegacySettings(context: Context) {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val legacyKey = context.getString(R.string.peertube_selected_instance_key)
        val json = prefs.getString(legacyKey, null) ?: return
        runCatching {
            val url = JsonParser.`object`().from(json).getString("url")
            val pluginPrefs = AndroidPluginPreferences(context, "org.pipepipe.plugin.peertube")
            if (url != null && pluginPrefs.getString("instance_url") == null) {
                pluginPrefs.putString("instance_url", url)
            }
        }
        prefs.edit { remove(legacyKey) }
    }

    @JvmStatic
    fun isPluginService(service: StreamingService): Boolean = loaded.containsKey(service.serviceId)

    fun getLoadError(pluginId: String): String? = loadErrors[pluginId]

    fun isLoaded(pluginId: String): Boolean = loaded.values.any { it.pluginId == pluginId }

    /**
     * Resolve a class defined by a loaded plugin, for deserializing objects (filters, link
     * handlers, ...) that plugins put into saved state. Returns null if no plugin defines it.
     */
    @JvmStatic
    fun findPluginClass(name: String): Class<*>? {
        for ((_, loader) in classLoaders) {
            try {
                return Class.forName(name, false, loader)
            } catch (_: ClassNotFoundException) {
                // try the next plugin
            }
        }
        return null
    }

    /**
     * The plugin that defines the given class, or null for host classes. A plugin class
     * loader delegates to the host first, so a class is only the plugin's own when the
     * loaded class reports that loader.
     */
    private fun pluginOf(className: String): PluginManifest? {
        for ((manifest, loader) in classLoaders) {
            val defined = runCatching { Class.forName(className, false, loader) }.getOrNull()
            if (defined != null && defined.classLoader === loader) {
                return manifest
            }
        }
        return null
    }

    /**
     * The plugin a failure comes from, or null when no plugin code appears in it. Used to
     * send bug reports to the plugin's author instead of the PipePipe tracker.
     *
     * A plugin is blamed as soon as one of its classes appears in the stack traces, not
     * only at the top: a plugin bug usually surfaces inside a host or library frame it
     * called into.
     */
    private fun findPluginInStackTraces(stackTraces: Array<String>): PluginManifest? {
        if (classLoaders.isEmpty()) {
            return null
        }
        val seen = HashSet<String>()
        for (trace in stackTraces) {
            val candidates = FRAME_CLASS.findAll(trace) + THROWN_CLASS.findAll(trace)
            for (match in candidates) {
                val className = match.groupValues[1]
                if (seen.size >= MAX_BLAME_CANDIDATES) {
                    return null
                }
                if (seen.add(className)) {
                    pluginOf(className)?.let { return it }
                }
            }
        }
        return null
    }

    /**
     * Who owns a failure, so that a report is filed where it can be fixed.
     *
     * @param plugin the third party plugin at fault, or null for a PipePipe failure
     * @param issueUrl the plugin's tracker, null when the plugin declares none and none
     * can be derived from where it was installed from
     */
    data class IssueTarget(val plugin: PluginManifest?, val issueUrl: String?)

    /**
     * Decide where a failure should be reported. Plugins from the builtin repository are
     * reported to the builtin plugins repository, derived from its URL.
     */
    @JvmStatic
    @JvmOverloads
    fun issueTargetFor(
        stackTraces: Array<String>,
        context: Context = appContext(),
    ): IssueTarget {
        val manifest = findPluginInStackTraces(stackTraces) ?: return IssueTarget(null, null)
        val repository = getInstalled(context)
            .firstOrNull { it.pluginId == manifest.pluginId }
            ?.repositoryUrl
        val declared = manifest.issueUrl
        if (declared != null) {
            return IssueTarget(manifest, declared)
        }
        // the community index lists plugins hosted elsewhere, so it is not their tracker
        val derived = if (repository == null || repository == AWESOME_REPOSITORY) {
            null
        } else {
            gitHubIssuesUrlOf(repository)
        }
        return IssueTarget(manifest, derived)
    }

    /** The issue tracker of the GitHub repository hosting a file, or null for other hosts. */
    private fun gitHubIssuesUrlOf(fileUrl: String): String? {
        val uri = runCatching { URI(fileUrl) }.getOrNull() ?: return null
        if (uri.host !in GITHUB_HOSTS) {
            return null
        }
        val segments = uri.path.orEmpty().split('/').filter { it.isNotEmpty() }
        if (segments.size < 2) {
            return null
        }
        return "https://github.com/${segments[0]}/${segments[1]}/issues"
    }

    /**
     * Resolves host classes first, then classes of loaded plugins. Set it on Bundles that may
     * hold plugin defined Serializable objects, so that they survive process death.
     */
    @JvmStatic
    val hostAndPluginsClassLoader: ClassLoader =
        object : ClassLoader(PluginManager::class.java.classLoader) {
            override fun findClass(name: String): Class<*> =
                findPluginClass(name) ?: throw ClassNotFoundException(name)
        }

    // ---- Revocations ----

    /** Repositories whose revocations apply to every installed plugin, wherever it came from. */
    private val GLOBAL_REVOKERS = listOf(BUILTIN_REPOSITORY, AWESOME_REPOSITORY)

    /** Last fetched revocations, by repository url. */
    private fun getRevocations(context: Context): Map<String, List<PluginRepository.Revocation>> {
        val json = state(context).getString(KEY_REVOKED, null) ?: return emptyMap()
        return runCatching {
            val o = JsonParser.`object`().from(json)
            o.keys.associateWith { url ->
                val array = o.getArray(url)
                (0 until array.size).map { i ->
                    val r = array.getObject(i)
                    PluginRepository.Revocation(
                        r.getString("pluginId"), r.getInt("maxVersionCode"), r.getString("reason", null)
                    )
                }
            }
        }.getOrDefault(emptyMap())
    }

    private fun saveRevocations(context: Context, revocations: Map<String, List<PluginRepository.Revocation>>) {
        val o = JsonObject()
        revocations.forEach { (url, list) ->
            o[url] = JsonArray(
                list.map {
                    JsonObject().apply {
                        put("pluginId", it.pluginId)
                        put("maxVersionCode", it.maxVersionCode)
                        put("reason", it.reason)
                    }
                }
            )
        }
        state(context).edit { putString(KEY_REVOKED, JsonWriter.string(o)) }
    }

    private fun revocationFor(
        context: Context,
        repositoryUrl: String,
        pluginId: String,
        versionCode: Int,
    ): PluginRepository.Revocation? = getRevocations(context)
        .filterKeys { it in GLOBAL_REVOKERS || it == repositoryUrl }
        .values.flatten()
        .firstOrNull { it.matches(pluginId, versionCode) }

    private fun revokedMessage(context: Context, revocation: PluginRepository.Revocation): String =
        revocation.reason?.let { context.getString(R.string.plugin_revoked_reason, it) }
            ?: context.getString(R.string.plugin_revoked)

    /**
     * Fetch the revocations of the repositories that matter for the installed plugins, in
     * the background. Called once per start; what it finds applies from the next start.
     * Repositories that fail to load keep their previous revocations.
     */
    private fun refreshRevocations(context: Context) {
        val installed = getInstalled(context)
        if (installed.isEmpty()) {
            return
        }
        val urls = (GLOBAL_REVOKERS + installed.map { it.repositoryUrl }).distinct()
        Completable.fromAction {
            val previous = getRevocations(context)
            val updated = urls.associateWith { url ->
                runCatching { fetchRepository(url).revoked }.getOrElse {
                    Log.w(TAG, "Cannot check revocations of $url", it)
                    previous[url].orEmpty()
                }
            }
            saveRevocations(context, updated)
        }.subscribeOn(Schedulers.io()).subscribe({}, { Log.e(TAG, "Revocation check failed", it) })
    }

    // ---- Network operations, call from a background thread ----

    @Throws(IOException::class, PluginException::class)
    fun fetchRepository(url: String): PluginRepository {
        val body = download(url, 2L * 1024 * 1024).toString(Charsets.UTF_8)
        return PluginRepository.parse(url, body)
    }

    /**
     * Download, verify and install a plugin package. Takes effect after a restart.
     */
    @Throws(IOException::class, PluginException::class)
    fun install(
        context: Context,
        repositoryUrl: String,
        entry: PluginRepository.Entry,
        expectedServiceId: Int? = null,
    ) {
        if (!isEnabled(context)) {
            throw PluginException("Plugins are disabled")
        }
        if (!entry.isApiCompatible) {
            throw PluginException("Plugin requires API ${entry.apiVersion}")
        }
        val existing = getInstalled(context).firstOrNull { it.pluginId == entry.pluginId }
        if (existing != null && existing.publicKey != entry.publicKey) {
            throw PluginException(context.getString(R.string.plugin_key_changed))
        }
        revocationFor(context, repositoryUrl, entry.pluginId, entry.versionCode)?.let {
            throw PluginException(revokedMessage(context, it))
        }

        val dir = pluginDir(context).apply { mkdirs() }
        val tmp = File.createTempFile("plugin-", ".tmp", dir)
        val target = File(dir, "${entry.pluginId}-${entry.versionCode}${PluginPackage.FILE_EXTENSION}")
        try {
            tmp.writeBytes(download(entry.packageUrl, MAX_PACKAGE_SIZE))
            PluginPackage.verify(tmp, entry.sha256, entry.signature, entry.publicKey)
            val manifest = PluginPackage.readManifest(tmp)
            if (manifest.pluginId != entry.pluginId || manifest.versionCode != entry.versionCode ||
                manifest.name != entry.name
            ) {
                throw PluginException("Package does not match repository entry")
            }
            if (entry.author != null && manifest.author != entry.author) {
                throw PluginException("Package does not match repository entry")
            }
            if (!manifest.isApiCompatible) {
                throw PluginException("Plugin requires API ${manifest.apiVersion}")
            }
            if (!PluginPackage.hasDex(tmp)) {
                throw PluginException("Package has no Android code")
            }
            val id = serviceIdFor(manifest)
            if (expectedServiceId != null && expectedServiceId != id) {
                throw PluginException("Plugin does not provide service $expectedServiceId")
            }
            val plugin = InstalledPlugin(
                entry.pluginId, entry.name, entry.versionCode, entry.versionName,
                entry.publicKey, repositoryUrl, target.name, manifest.author, id,
                entry.sha256,
            )
            commitInstall(context, tmp, target, plugin)
        } finally {
            tmp.delete()
        }
    }

    // Recheck ownership after downloading: another install or removal may have finished.
    @Synchronized
    private fun commitInstall(context: Context, tmp: File, target: File, plugin: InstalledPlugin) {
        val installed = getInstalled(context)
        val existing = installed.firstOrNull { it.pluginId == plugin.pluginId }
        if (existing != null && existing.publicKey != plugin.publicKey) {
            throw PluginException(context.getString(R.string.plugin_key_changed))
        }
        val dir = pluginDir(context)
        for (other in installed) {
            // Older installations did not persist the ID. Include pending and disabled plugins.
            val id = other.serviceId ?: serviceIdFor(PluginPackage.readManifest(File(dir, other.fileName)))
            if (other.pluginId == plugin.pluginId) {
                if (id != plugin.serviceId) throw PluginException("Updates cannot change the service ID")
            } else if (id == plugin.serviceId) {
                throw PluginException("Service $id is in use. Uninstall ${other.name} first.")
            }
        }
        if (!tmp.renameTo(target)) {
            throw IOException("Cannot move plugin package")
        }
        // Android 14+ refuses to load writable dex files
        target.setWritable(false, false)
        saveInstalled(context, installed.filter { it.pluginId != plugin.pluginId } + plugin)
        if (existing != null && existing.fileName != target.name) {
            File(dir, existing.fileName).delete()
        }
        codeCacheDir(context, plugin.pluginId).deleteRecursively()
    }

    /**
     * Remove a plugin package. Its service id, settings and the user's data stay, so
     * reinstalling restores everything. Takes effect after a restart.
     */
    @Synchronized
    fun uninstall(context: Context, pluginId: String) {
        val installed = getInstalled(context)
        val plugin = installed.firstOrNull { it.pluginId == pluginId } ?: return
        saveInstalled(context, installed.filter { it.pluginId != pluginId })
        runCatching { resolvePluginFile(context, plugin.fileName).delete() }
        codeCacheDir(context, pluginId).deleteRecursively()
    }

    @Throws(IOException::class)
    private fun download(url: String, maxBytes: Long): ByteArray {
        val safeUrl = try {
            requireHttpsUrl(url)
        } catch (e: PluginException) {
            throw IOException(e.message, e)
        }
        val request = Request.Builder().url(safeUrl)
            .header("User-Agent", DownloaderImpl.USER_AGENT)
            .build()
        DownloaderImpl.getInstance().client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("HTTP ${response.code} for $url")
            }
            val body = response.body
            val length = body.contentLength()
            if (length > maxBytes) {
                throw IOException("Response too large")
            }
            val source = body.source()
            // request() returns true when at least maxBytes + 1 bytes are available
            if (source.request(maxBytes + 1)) {
                throw IOException("Response too large")
            }
            return source.readByteArray()
        }
    }
}
