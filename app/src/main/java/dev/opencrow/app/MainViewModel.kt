package dev.opencrow.app

import android.app.Application
import android.os.Environment
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.opencrow.agent.Agent
import dev.opencrow.agent.AgentEvent
import dev.opencrow.agent.Approver
import dev.opencrow.agent.ChatTitles
import dev.opencrow.agent.GitHubAuth
import dev.opencrow.agent.GitHubTools
import dev.opencrow.agent.PluginTools
import dev.opencrow.agent.RecordTools
import dev.opencrow.agent.SubagentTools
import dev.opencrow.agent.WebTools
import dev.opencrow.agent.ChatMessage
import dev.opencrow.agent.ConversationStore
import dev.opencrow.agent.DeepSeekClient
import dev.opencrow.agent.FunctionCall
import dev.opencrow.agent.RemoteDshClient
import dev.opencrow.agent.RemoteEvent
import dev.opencrow.agent.RemoteException
import dev.opencrow.agent.RemotePairing
import dev.opencrow.agent.RemoteTranscript
import dev.opencrow.agent.ToolCall
import dev.opencrow.agent.Workspace
import dev.opencrow.cost.BudgetGuard
import dev.opencrow.cost.BudgetVerdict
import dev.opencrow.cost.CostLedger
import dev.opencrow.cost.DeepSeekPricing
import dev.opencrow.cost.Usage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File

enum class Screen { Chat, Settings, Files, Preview, Usage, Display }

data class PendingApproval(val call: ToolCall, val outsideProject: Boolean, val answer: CompletableDeferred<Boolean>, val note: String? = null)

data class ChatInfo(val id: String, val title: String?, val updated: Long)

data class CostSummary(val usage: Usage, val costUsd: Double, val uncachedUsd: Double)

/** What one turn (a user message and all the requests it caused) cost. */
data class TurnUsage(val seconds: Long, val usage: Usage, val costUsd: Double, val requests: Int)

data class ChatStats(val turns: Int, val steps: Int, val tokens: Long, val hitRate: Double?, val costUsd: Double, val usage: Usage = Usage.ZERO)

sealed interface GitHubSignIn {
    data object Idle : GitHubSignIn
    data object Starting : GitHubSignIn
    /** Waiting for the user to enter [code] on github.com. */
    data class Waiting(val code: GitHubAuth.DeviceCode) : GitHubSignIn
    data class Failed(val message: String) : GitHubSignIn
}

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object UpToDate : UpdateState
    /** [changes]: every build newer than the installed one, newest first (what the update contains). */
    data class Available(val release: Release, val changes: List<Release> = listOf(release)) : UpdateState
    data class Downloading(val progress: Float) : UpdateState
    data object Installing : UpdateState
    data class Failed(val message: String) : UpdateState
}

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val ctx get() = getApplication<Application>()
    private val vault = KeyVault(app)
    private val githubVault = KeyVault(app, KeyVault.GITHUB)
    /** Expiring sign-ins (GitHub Apps) come with a refresh token, kept encrypted like the token. */
    private val githubRefreshVault = KeyVault(app, "github_refresh")
    private val pluginsDir = File(app.filesDir, "plugins")
    private val settingsStore = SettingsStore(app)
    private val usageLog = UsageLog(File(app.filesDir, "usage.csv"))
    private val projectsRoot = File(app.getExternalFilesDir(null) ?: app.filesDir, "projects").apply { mkdirs() }
    private val conversationsRoot = File(app.filesDir, "conversations").apply { mkdirs() }

    var screen by mutableStateOf(Screen.Chat)
    /** Settings tab: 0 Models, 1 Providers, 2 Theme, 3 Misc. */
    var settingsTab by mutableStateOf(0)
    var settings by mutableStateOf(settingsStore.load()); private set
    var hasApiKey by mutableStateOf(vault.get() != null); private set
    /** Set once the user has been through the setup screen. */
    var setupDone by mutableStateOf(ctx.getSharedPreferences("ui", 0).getBoolean("setupDone", false)); private set
    val projects = mutableStateListOf<String>()
    var project by mutableStateOf<String?>(null); private set
    /** Chats of the open project, most recent first. */
    val chats = mutableStateListOf<ChatInfo>()
    var chatId by mutableStateOf<String?>(null); private set
    var chatTitle by mutableStateOf<String?>(null); private set
    /** "build" (the agent can use tools) or "talk" (plain chat, no tools). Fixed once the chat starts. */
    var chatMode by mutableStateOf("build"); private set

    val messages = mutableStateListOf<ChatMessage>()
    var streamingText by mutableStateOf("")
    /** The tool call running now, when it started, and the output it printed so far (tail). */
    var liveCallId by mutableStateOf<String?>(null)
    var liveStartedAt by mutableStateOf(0L)
    var liveOutput by mutableStateOf("")
    var streamingReasoning by mutableStateOf("")
    var running by mutableStateOf(false); private set
    // Declared before init: init opens the last project, which clears the queue.
    /** Messages typed while the agent works: handed over at its next step, or sent when it finishes. */
    val queued = androidx.compose.runtime.mutableStateListOf<String>()
    /** Queued text handed back to the input box after Stop. */
    var restoreInput by mutableStateOf<String?>(null)
    private var stoppedByUser = false

    // ---------- the PC: DeepSeek Harness reached through the OpenCrow bridge ----------
    private val pcVault = KeyVault(app, "pc_token")
    /** Where the bridge listens (http://host:port), once paired. */
    var pcAddress by mutableStateOf(app.getSharedPreferences("ui", 0).getString("pcAddress", null)); private set
    var pcName by mutableStateOf(app.getSharedPreferences("ui", 0).getString("pcName", null) ?: "My PC"); private set
    /** True while the chat screen is showing the PC instead of a project on the phone. */
    var onPc by mutableStateOf(false); private set
    var pcEffort by mutableStateOf("high"); private set
    var pcModel by mutableStateOf(""); private set
    /** Progress or the last problem while pairing (Settings). */
    var pcStatus by mutableStateOf<String?>(null); private set
    private var pcStream: Job? = null
    private var pcTranscript = RemoteTranscript()
    private var pcApproval: Job? = null
    private var pcPrompt: Job? = null
    /** The thinking level of whichever agent the chat talks to. */
    val thinking get() = if (onPc) pcEffort else settings.thinking

    var activity by mutableStateOf<String?>(null); private set
    var error by mutableStateOf<String?>(null)
    var notice by mutableStateOf<String?>(null)
    var pending by mutableStateOf<PendingApproval?>(null); private set
    var cost by mutableStateOf(CostSummary(Usage.ZERO, 0.0, 0.0)); private set
    var chatStats by mutableStateOf(ChatStats(0, 0, 0, null, 0.0)); private set
    val perms = mutableStateMapOf<Perm, Boolean>()
    var update by mutableStateOf<UpdateState>(UpdateState.Idle); private set
    /** When the running turn started (epoch ms), for the live "Working · 5s" header. */
    var turnStartedAt by mutableStateOf(0L); private set
    /** Time and cost of each turn, keyed by the turn's user-message ordinal (0-based). */
    val turnUsage = mutableStateMapOf<Int, TurnUsage>()
    var appVisible = true
    /** HTML file shown in the in-app preview, and the screen to return to. */
    var previewFile by mutableStateOf<File?>(null); private set
    var previewReturn = Screen.Chat; private set
    /** Signed-in GitHub account name, or null. */
    var githubLogin by mutableStateOf(ctx.getSharedPreferences("ui", 0).getString("githubLogin", null)?.takeIf { githubVault.get() != null }); private set
    var githubSignIn by mutableStateOf<GitHubSignIn>(GitHubSignIn.Idle); private set
    private var signInJob: kotlinx.coroutines.Job? = null
    val providerStore = ProviderStore(app)
    val providers = mutableStateListOf<ProviderEntry>().apply { addAll(providerStore.load()) }
    private val pricer = AppPricer { providers.toList() }
    /** The model for the message being processed (the router can choose per message). */
    @Volatile private var currentModel: String = settingsStore.load().model
    val linux = LinuxEnv(app)
    /** The open chat's subagent tool (declared before init: buildAgent sets it during startup). */
    private var subagents: SubagentTools? = null
    /** Linux environment status line for Settings; null when idle. */
    var linuxProgress by mutableStateOf<String?>(null); private set
    var linuxInstalled by mutableStateOf(linux.installed); private set

    /** The phone's GPU and hardware encoder for Linux, through the `opencrow` command. */
    init { linux.pluginsDir = pluginsDir }

    private val renderService = RenderService(linux, { storageReady }, { listOf(projectsRoot, ctx.cacheDir) }) { h, o, secs, fps -> record(h, o, secs, fps) }

    // ---------- the Linux virtual screen ----------
    /** "Installing the screen…" etc. while it starts, else null. */
    var displayStatus by mutableStateOf<String?>(null); private set

    /** Termux-style wakelock that stays on between tasks (Settings > Misc > Keep awake). */
    var keepAwake by mutableStateOf(AgentService.keepAwake(app)); private set
    fun changeKeepAwake(on: Boolean) { AgentService.setKeepAwake(ctx, on); keepAwake = on }
    init { if (keepAwake) AgentService.setKeepAwake(app, true) }
    val display = DisplayManager(app, linux, { File(projectsRoot, project ?: "scratch").apply { mkdirs() } }, { if (storageReady) File("/storage") else null }) { s ->
        viewModelScope.launch(Dispatchers.Main) { displayStatus = s }
    }
    var xfceInstalled by mutableStateOf(display.xfceInstalled); private set
    var screenResolution by mutableStateOf(display.resolution); private set
    var screenDesktop by mutableStateOf(display.desktop); private set

    init {
        // The screen only runs while someone uses it: stop it after 10 idle minutes.
        viewModelScope.launch {
            while (true) {
                kotlinx.coroutines.delay(60_000)
                val inUse = screen == Screen.Display || running
                withContext(Dispatchers.IO) { display.stopIfIdle(inUse) }
            }
        }
    }

    fun changeScreenResolution(r: String) { display.resolution = r; screenResolution = r }
    fun changeScreenDesktop(d: String) { display.desktop = d; screenDesktop = display.desktop }

    /** XFCE is a full desktop (~200 MB); only the user installs it, from Settings. */
    fun installXfce() {
        if (!linux.installed) return
        displayStatus = "Installing XFCE (about 200 MB)…"
        viewModelScope.launch {
            val r = withContext(Dispatchers.IO) {
                linux.run(File(ctx.cacheDir, "linux-test").apply { mkdirs() }, null,
                    "apk add --no-progress xfce4 xfce4-terminal dbus-x11 adwaita-icon-theme hicolor-icon-theme librsvg gdk-pixbuf font-dejavu 2>&1 | tail -3", 1800)
            }
            xfceInstalled = display.xfceInstalled
            displayStatus = if (xfceInstalled) null else "XFCE install failed: ${r.text.take(200)}"
            if (xfceInstalled) changeScreenDesktop("xfce")
        }
    }

    fun removeXfce() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                display.stop()
                linux.run(File(ctx.cacheDir, "linux-test").apply { mkdirs() }, null, "apk del -q xfce4 xfce4-terminal 2>&1 | tail -2", 600)
            }
            xfceInstalled = display.xfceInstalled
            changeScreenDesktop("openbox")
        }
    }

    // ---------- MCP servers ----------
    private val mcpStore = McpStore(app)
    private val mcp = McpManager(mcpStore, linux) { if (storageReady) File("/storage") else null }
    var mcpServers by mutableStateOf(mcpStore.load()); private set
    /** Per server: "Testing…", "5 tools: a, b…" or an error, shown under it in Settings. */
    val mcpStatus = androidx.compose.runtime.mutableStateMapOf<String, String>()

    /** Adds or replaces a server. Returns an error message, or null when saved. */
    fun saveMcpServer(name: String, urlOrCommand: String, token: String): String? {
        val id = McpStore.cleanId(name)
        if (id.isEmpty()) return "Give the server a name (letters and numbers)."
        val v = urlOrCommand.trim()
        if (v.isEmpty()) return "Enter a URL or a command."
        val remote = v.startsWith("http://") || v.startsWith("https://")
        val cfg = McpServerConfig(id, url = v.takeIf { remote }, command = v.takeIf { !remote })
        mcp.close(id)
        mcpStore.save(mcpStore.load().filter { it.id != id } + cfg)
        if (remote) mcpStore.token(id).set(token.ifBlank { null }) else mcpStore.token(id).set(null)
        mcpServers = mcpStore.load()
        testMcpServer(cfg)
        return null
    }

    fun setMcpEnabled(id: String, on: Boolean) {
        if (!on) mcp.close(id)
        mcpStore.save(mcpStore.load().map { if (it.id == id) it.copy(enabled = on) else it })
        mcpServers = mcpStore.load()
    }

    fun removeMcpServer(id: String) {
        mcp.close(id)
        mcpStore.token(id).set(null)
        mcpStore.save(mcpStore.load().filter { it.id != id })
        mcpServers = mcpStore.load()
        mcpStatus.remove(id)
    }

    fun testMcpServer(cfg: McpServerConfig) {
        mcpStatus[cfg.id] = if (cfg.isRemote || linux.installed) "Connecting…" else "Connecting… (first run of npx/uvx can take a minute)"
        viewModelScope.launch {
            val r = withContext(Dispatchers.IO) { mcp.test(cfg, File(projectsRoot, project ?: "scratch")) }
            mcpStatus[cfg.id] = r.fold(
                { t -> if (t.isEmpty()) "Connected, but it offers no tools." else "${t.size} tool${if (t.size == 1) "" else "s"}: ${t.take(6).joinToString(", ")}${if (t.size > 6) "…" else ""}" },
                { "Error: ${it.message}" },
            )
        }
    }
    var linuxSize by mutableStateOf(0L); private set
    /** A recording the agent is waiting for; MainActivity shows the recording window. */
    var recording by mutableStateOf<RecordRequest?>(null); private set
    val plugins = mutableStateListOf<PluginTools.Plugin>()

    private var ledger = CostLedger(AppPricer { emptyList() })
    private var agent: Agent? = null
    private var store: ConversationStore? = null

    init {
        rebuildLedger()
        refreshProjects()
        refreshPermissions()
        refreshPlugins()
        ctx.getSharedPreferences("ui", 0).getString("lastProject", null)?.let { if (File(projectsRoot, it).isDirectory) openProject(it) }
        if (project == null) projects.firstOrNull()?.let { openProject(it) }
        checkForUpdate(silent = true)
    }

    val workspaceDir: File? get() = if (onPc) null else project?.let { File(projectsRoot, it) }
    val storageReady: Boolean get() = settings.storageAccess && perms[Perm.Storage] == true

    // ---------- setup and permissions ----------

    fun refreshPermissions() { Perm.entries.forEach { perms[it] = Permissions.granted(ctx, it) } }

    fun finishSetup() {
        setupDone = true
        ctx.getSharedPreferences("ui", 0).edit().putBoolean("setupDone", true).apply()
        if (perms[Perm.Storage] == true && !settings.storageAccess) saveSettings(settings.copy(storageAccess = true), null)
    }

    fun saveApiKey(key: String): Boolean {
        vault.set(key)
        hasApiKey = vault.get() != null
        return hasApiKey
    }

    // ---------- projects ----------

    fun refreshProjects() {
        projects.clear()
        projects += projectsRoot.listFiles().orEmpty().filter { it.isDirectory }.sortedByDescending { it.lastModified() }.map { it.name }
    }

    fun createProject(raw: String): String? {
        val name = raw.trim().replace(Regex("[^\\p{L}\\p{N}._ -]"), "").take(60).trim()
        if (name.isEmpty() || name.startsWith(".")) return "Use letters, numbers, spaces, dots or dashes."
        if (File(projectsRoot, name).exists()) return "A project with that name already exists."
        File(projectsRoot, name).mkdirs()
        refreshProjects()
        openProject(name)
        return null
    }

    fun deleteProject(name: String) {
        if (running && project == name) return
        File(projectsRoot, name).deleteRecursively()
        File(conversationsRoot, name).deleteRecursively()
        if (project == name) { project = null; store = null; agent = null; messages.clear(); chats.clear(); chatId = null; chatTitle = null }
        refreshProjects()
        projects.firstOrNull()?.let { openProject(it) }
    }

    fun openProject(name: String) {
        queued.clear()
        if (running) return
        leavePc()
        project = name
        ctx.getSharedPreferences("ui", 0).edit().putString("lastProject", name).apply()
        migrateSingleChat(name)
        refreshChats()
        val last = ctx.getSharedPreferences("ui", 0).getString("lastChat:$name", null)
        val id = chats.firstOrNull { it.id == last }?.id ?: chats.firstOrNull()?.id ?: createChatDir(name)
        openChat(id)
    }

    // ---------- PC functions ----------

    private fun pcClient(): RemoteDshClient? {
        val a = pcAddress ?: return null
        val t = pcVault.get() ?: return null
        return RemoteDshClient(a, t)
    }

    /** Pairs with the bridge (a pair link or an address, plus the token) and opens it. */
    fun connectPc(address: String, token: String) {
        val p = RemotePairing.parse(address) ?: run { pcStatus = "That isn't an address. Paste the pair link the bridge prints, or host:port."; return }
        val tok = token.trim().ifEmpty { p.token } ?: run { pcStatus = "Enter the token the bridge printed."; return }
        pcStatus = "Connecting…"
        viewModelScope.launch {
            try {
                val info = withContext(Dispatchers.IO) { RemoteDshClient(p.baseUrl, tok).info() }
                pcVault.set(tok)
                pcAddress = p.baseUrl; pcName = info.host.ifBlank { "My PC" }
                ctx.getSharedPreferences("ui", 0).edit().putString("pcAddress", p.baseUrl).putString("pcName", pcName).apply()
                pcStatus = null
                openPc()
            } catch (e: RemoteException) { pcStatus = e.message }
        }
    }

    fun forgetPc() {
        if (running && onPc) return
        leavePc()
        pcVault.set(null); pcAddress = null; pcStatus = null
        ctx.getSharedPreferences("ui", 0).edit().remove("pcAddress").remove("pcName").apply()
        if (project == null || project == pcName) { project = null; messages.clear(); chats.clear(); chatId = null; chatTitle = null }
        projects.firstOrNull()?.let { openProject(it) }
    }

    /** Shows the PC in the chat screen: its chats on the list, the latest one open. */
    fun openPc() {
        if (running) return
        val c = pcClient() ?: return
        queued.clear(); stopPcStream()
        onPc = true; project = pcName; store = null; agent = null
        chats.clear(); messages.clear(); chatId = null; chatTitle = null
        streamingText = ""; streamingReasoning = ""; error = null; notice = null; activity = null; pending = null
        screen = Screen.Chat
        viewModelScope.launch {
            try {
                val (info, list) = withContext(Dispatchers.IO) { c.info() to c.chats() }
                if (!onPc) return@launch
                pcEffort = info.effort.ifEmpty { "high" }; pcModel = info.model
                chats += list.map { ChatInfo(it.id, it.title.ifEmpty { null }, it.updated) }
                if (chatId == null) list.firstOrNull()?.let { openPcChat(it.id) }
            } catch (e: RemoteException) { error = e.message }
        }
    }

    private fun leavePc() {
        if (!onPc) return
        stopPcStream()
        onPc = false; project = null; running = false; activity = null; pending = null; liveCallId = null
        chats.clear(); messages.clear(); chatId = null; chatTitle = null
    }

    private fun stopPcStream() { pcStream?.cancel(); pcStream = null; pcApproval?.cancel(); pcApproval = null }

    private fun startBlankPcChat() {
        stopPcStream()
        chatId = null; chatTitle = null; messages.clear(); pcTranscript = RemoteTranscript()
        running = false; activity = null; pending = null; liveCallId = null; error = null
    }

    private fun openPcChat(id: String) {
        stopPcStream()
        chatId = id; chatTitle = chats.firstOrNull { it.id == id }?.title
        messages.clear(); streamingText = ""; streamingReasoning = ""
        running = false; activity = null; pending = null; liveCallId = null; error = null; notice = null
        screen = Screen.Chat
        startPcStream(id)
    }

    /** Follows the chat for as long as it is open, and picks up where it left off after a dropped connection. */
    private fun startPcStream(id: String) {
        val c = pcClient() ?: return
        val t = RemoteTranscript(); pcTranscript = t
        pcStream = viewModelScope.launch {
            var wait = 1000L
            while (true) {
                val began = System.currentTimeMillis()
                try {
                    c.stream(id, t.lastSeq) { seq, e -> viewModelScope.launch(Dispatchers.Main) { if (pcTranscript === t) onPcEvent(c, id, t, seq, e) } }
                } catch (e: RemoteException) {
                    if (e.code in 400..499) { error = e.message; running = false; return@launch }
                    notice = "Lost the connection to the PC. Reconnecting…"
                }
                if (System.currentTimeMillis() - began > 10_000) wait = 1000
                kotlinx.coroutines.delay(wait); wait = (wait * 2).coerceAtMost(10_000)
            }
        }
    }

    private fun onPcEvent(c: RemoteDshClient, id: String, t: RemoteTranscript, seq: Int, e: RemoteEvent) {
        if (notice?.startsWith("Lost the connection") == true) notice = null
        val changed = t.apply(seq, e)
        when (e) {
            is RemoteEvent.Status -> {
                if (e.running && !running) turnStartedAt = System.currentTimeMillis()
                running = e.running
                if (e.running) { if (activity == null) activity = "Thinking" }
                else {
                    activity = null; liveCallId = null; pending = null
                    pcRefreshChats(c)
                    if (queued.isNotEmpty()) {
                        val next = queued.joinToString("\n\n"); queued.clear()
                        if (stoppedByUser) restoreInput = next else pcSend(next)
                    }
                }
            }
            is RemoteEvent.Assistant -> e.toolCalls.lastOrNull()?.let { call ->
                activity = toolLabel(call.function.name); liveCallId = call.id; liveStartedAt = System.currentTimeMillis(); liveOutput = ""
            }
            is RemoteEvent.ToolResult -> { activity = "Thinking"; if (e.callId == liveCallId) { liveCallId = null; liveOutput = "" } }
            is RemoteEvent.Approval -> {
                val call = t.callFor(e.callId) ?: ToolCall(e.callId.orEmpty(), function = FunctionCall(e.toolName ?: "bash", "{}"))
                val answer = CompletableDeferred<Boolean>()
                pending = PendingApproval(call, outsideProject = false, answer, note = e.reason?.ifBlank { null })
                pcApproval?.cancel()
                pcApproval = viewModelScope.launch {
                    val ok = answer.await()
                    if (pending?.answer === answer) pending = null
                    try { withContext(Dispatchers.IO) { c.approve(id, e.requestId, ok) } } catch (x: RemoteException) { error = x.message }
                }
            }
            is RemoteEvent.ApprovalDone -> { pcApproval?.cancel(); pending = null }
            else -> {}
        }
        t.title?.let { title -> if (chatTitle != title) { chatTitle = title; chats.indexOfFirst { it.id == id }.takeIf { it >= 0 }?.let { chats[it] = chats[it].copy(title = title) } } }
        if (changed) {
            val n = t.messages.size
            if (n == messages.size + 1) messages.add(t.messages.last()) else { messages.clear(); messages += t.messages }
        }
    }

    private fun pcRefreshChats(c: RemoteDshClient) {
        viewModelScope.launch {
            val list = try { withContext(Dispatchers.IO) { c.chats() } } catch (_: RemoteException) { return@launch }
            if (!onPc) return@launch
            chats.clear(); chats += list.map { ChatInfo(it.id, it.title.ifEmpty { null }, it.updated) }
        }
    }

    private fun pcSend(text: String) {
        val c = pcClient() ?: return
        if ((text.isBlank() && pendingImages.isEmpty()) || running || addingImages) return
        stoppedByUser = false
        val images = pendingImages.mapNotNull { p ->
            val m = Regex("^data:([^;]+);base64,(.*)$", RegexOption.DOT_MATCHES_ALL).find(p.dataUrl) ?: return@mapNotNull null
            m.groupValues[2] to m.groupValues[1]
        }
        pendingImages.clear()
        val msg = text.trim().ifEmpty { "(image)" }
        running = true; error = null; notice = null; activity = "Thinking"; turnStartedAt = System.currentTimeMillis()
        pcPrompt = viewModelScope.launch {
            try {
                var id = chatId
                if (id == null) {
                    id = withContext(Dispatchers.IO) { c.createChat() }
                    chatId = id; chats.add(0, ChatInfo(id, null, System.currentTimeMillis())); startPcStream(id)
                }
                withContext(Dispatchers.IO) { c.prompt(id, msg, images) }
            } catch (e: RemoteException) { running = false; activity = null; error = e.message }
        }
    }

    private fun pcStop() {
        val c = pcClient() ?: return
        val id = chatId ?: return
        pending?.answer?.complete(false)
        viewModelScope.launch {
            pcPrompt?.join() // Stop tapped right after Send: let the message reach the PC first, or the stop would land before it
            try { withContext(Dispatchers.IO) { c.stop(id) } } catch (e: RemoteException) { error = e.message }
        }
    }

    private fun pcSetEffort(level: String) {
        val c = pcClient() ?: return
        viewModelScope.launch {
            try { withContext(Dispatchers.IO) { c.setEffort(level) }; pcEffort = level } catch (e: RemoteException) { error = e.message }
        }
    }

    // ---------- chats ----------

    private fun chatsDir(name: String) = File(conversationsRoot, name)
    private val chatDir: File? get() = project?.let { p -> chatId?.let { File(chatsDir(p), it) } }

    /** Before multiple chats, a project's single chat lived directly in its folder; move it into a chat folder. */
    private fun migrateSingleChat(name: String) {
        val dir = chatsDir(name)
        val legacy = listOf("conversation.jsonl", "session-id", "turns.csv", "durations.csv").map { File(dir, it) }.filter { it.exists() }
        if (legacy.isEmpty()) return
        val target = File(dir, "chat-" + System.currentTimeMillis().toString(36)).apply { mkdirs() }
        legacy.forEach { it.renameTo(File(target, it.name)) }
    }

    private fun createChatDir(name: String): String {
        val id = "chat-" + System.currentTimeMillis().toString(36)
        File(chatsDir(name), id).mkdirs()
        refreshChats()
        return id
    }

    private fun refreshChats() {
        val name = project ?: return
        chats.clear()
        chats += chatsDir(name).listFiles().orEmpty().filter { it.isDirectory }.map { d ->
            val log = File(d, "conversation.jsonl")
            ChatInfo(d.name, File(d, "title.txt").takeIf { it.exists() }?.readText()?.trim()?.ifEmpty { null }, if (log.exists()) log.lastModified() else d.lastModified())
        }.sortedByDescending { it.updated }
    }

    fun openChat(id: String) {
        queued.clear()
        if (onPc) { openPcChat(id); return }
        if (running) return
        val name = project ?: return
        val dir = File(chatsDir(name), id).apply { mkdirs() }
        chatId = id
        chatTitle = chats.firstOrNull { it.id == id }?.title
        ctx.getSharedPreferences("ui", 0).edit().putString("lastChat:$name", id).apply()
        val s = ConversationStore(dir)
        store = s
        if (!File(dir, "mode").exists() && s.messages().none { it.role == "user" }) {
            File(dir, "mode").writeText(ctx.getSharedPreferences("ui", 0).getString("lastChatMode", "build") ?: "build")
        }
        chatMode = chatModeOf(s)
        agent = buildAgent(name, s)
        messages.clear(); messages += s.messages()
        streamingText = ""; streamingReasoning = ""; error = null; notice = null; activity = null
        loadTurnUsage()
        refreshChatStats()
        screen = Screen.Chat
    }

    /** Starts a new chat in the project; the current one is kept in the list. */
    private fun chatModeOf(s: ConversationStore): String =
        runCatching { File(s.dir, "mode").readText().trim() }.getOrNull()?.takeIf { it == "talk" } ?: "build"

    /** Switch a new, empty chat between Build and Talk. New chats start in the mode used last. */
    fun chooseChatMode(mode: String) {
        val s = store ?: return
        val name = project ?: return
        if (running || messages.any { it.role == "user" }) return
        File(s.dir, "mode").writeText(mode)
        ctx.getSharedPreferences("ui", 0).edit().putString("lastChatMode", mode).apply()
        chatMode = mode
        agent = buildAgent(name, s)
    }

    fun newChat() {
        queued.clear()
        if (running) return
        if (onPc) { if (messages.any { it.role == "user" }) startBlankPcChat(); return }
        val name = project ?: return
        if (messages.none { it.role == "user" }) return // already on an empty chat
        openChat(createChatDir(name))
    }

    fun deleteChat(id: String) {
        if (onPc) return // chats on the PC are managed there
        val name = project ?: return
        if (running && id == chatId) return
        File(chatsDir(name), id).deleteRecursively()
        refreshChats()
        if (id == chatId) openChat(chats.firstOrNull()?.id ?: createChatDir(name))
    }

    /** After the first reply, ask DeepSeek for a short title (thinking off, no tools: a fraction of a cent). */
    private fun maybeTitleChat() {
        val dir = chatDir ?: return
        val titleFile = File(dir, "title.txt")
        if (titleFile.exists()) return
        val user = messages.firstOrNull { it.role == "user" }?.content ?: return
        val answer = messages.lastOrNull { it.role == "assistant" && !it.content.isNullOrBlank() }?.content ?: return
        val key = vault.get() ?: return
        val sessionId = store?.sessionId ?: return
        val forChat = chatId
        viewModelScope.launch {
            val title = withContext(Dispatchers.IO) {
                runCatching {
                    val (t, r) = ChatTitles.generate(key, AppSettings.BASE_URL, DeepSeekPricing.FLASH, user, answer)
                    r.usage?.let { u ->
                        val rec = ledger.record("$sessionId:title", u, DeepSeekPricing.FLASH, requestId = r.requestId)
                        usageLog.append(UsageEntry(rec.sessionId, rec.usage, rec.model, rec.at, rec.requestId), r.rawUsage)
                    }
                    t
                }.getOrNull()?.ifBlank { null } ?: ChatTitles.fallback(user)
            }
            runCatching { titleFile.writeText(title) }
            refreshChats()
            refreshCost()
            if (chatId == forChat) chatTitle = title
        }
    }

    /** `export K='v'; ...` for passing variables into a Linux command (env is reset inside proot). */
    private fun exports(env: Map<String, String>) =
        env.entries.joinToString("") { (k, v) -> "export $k='" + v.replace("'", "'\\''") + "'; " }

    private fun buildAgent(name: String, s: ConversationStore): Agent {
        val workspace = Workspace(File(projectsRoot, name), extraRoots = {
            if (storageReady) listOf(File("/storage"), Environment.getExternalStorageDirectory()) else emptyList()
        })
        val github = githubVault.get() != null
        val base = listOfNotNull(
            if (github) GitHubTools({ githubToken() }, workspace, onUnauthorized = {
                viewModelScope.launch(Dispatchers.Main) { githubExpired = true }
            }) else null,
            PluginTools(pluginsDir, workspace, if (linux.installed) { command, env, secs ->
                renderService.ensureStarted()
                linux.run(File(projectsRoot, name), if (storageReady) File("/storage") else null, exports(env) + command, secs)
            } else null),
            WebTools(workspace, AndroidImageEncoder, visionAvailable = { canSee(currentModel) }),
            RecordTools(workspace, ::record) { v -> if (canSee(currentModel)) videoFrameForModel(v, ctx.cacheDir) else null },
            dev.opencrow.agent.EncodeTools(workspace, HwEncoder::encode) { v -> if (canSee(currentModel)) videoFrameForModel(v, ctx.cacheDir) else null },
            if (linux.installed) dev.opencrow.agent.LinuxTools { command, secs, workdir ->
                // A full desktop is the user's call (Settings), not the agent's.
                if (Regex("""\bapk\s+(add|install)\b[^;&|\n]*\bxfce4""").containsMatchIn(command)) {
                    return@LinuxTools dev.opencrow.agent.ToolResult("Error: XFCE is only installed by the user, in Settings > Misc > Screen. Use the screen as it is (Openbox), or ask the user.", true)
                }
                renderService.ensureStarted()
                if (linux.gpuEnabled && !linux.glInstalled) runCatching { linux.installGl { } }
                linux.run(File(projectsRoot, name), if (storageReady) File("/storage") else null, command, secs, workdir)
            } else null,
            mcp.forProject(File(projectsRoot, name)).takeIf { it.isNotEmpty() }?.let { dev.opencrow.agent.McpTools(it) },
            if (linux.installed) dev.opencrow.agent.ScreenTools(display) else null,
        )
        val deepseek = DeepSeekClient(apiKey = { vault.get().orEmpty() }, baseUrl = AppSettings.BASE_URL, effort = { settings.thinking })
        val llm = dev.opencrow.agent.RoutingLlmClient(deepseek) { id -> providerClient(id) }
        val guard = BudgetGuard(ledger, settings.limitUsd)
        val approver = Approver { call -> approve(call, workspace) }
        val onUsage: (dev.opencrow.cost.TurnRecord, String?) -> Unit = { r, raw -> usageLog.append(UsageEntry(r.sessionId, r.usage, r.model, r.at, r.requestId), raw) }
        val subDir = File(chatDir ?: File(conversationsRoot, name), "subagents")
        // Helpers share the project, tools, budget and approvals, but not the subagent tool itself.
        val subs = SubagentTools(subDir, { cs ->
            cs.useSessionId("${s.sessionId}:sub:${System.currentTimeMillis().toString(36)}")
            Agent(cs, llm, workspace, ledger, guard, approver, { currentModel }, SubagentTools.systemPrompt(name),
                maxSteps = 30, onUsage = onUsage, extraTools = base)
        }) { description, e ->
            viewModelScope.launch(Dispatchers.Main) {
                when (e) {
                    is AgentEvent.ToolStarted -> activity = "Subagent: $description · ${toolLabel(e.name).lowercase()}"
                    is AgentEvent.StepCompleted -> store?.let { onEvent(e, it) }
                    else -> Unit
                }
            }
        }
        subagents = subs
        val talk = chatModeOf(s) == "talk"
        return Agent(
            extraTools = if (talk) emptyList() else base + subs,
            store = s,
            llm = llm,
            workspace = workspace,
            ledger = ledger,
            guard = guard,
            approver = approver,
            model = { currentModel },
            systemPrompt = if (talk) Agent.talkSystemPrompt()
                else Agent.defaultSystemPrompt(name, github = github, linux = linux.installed, gpu = linux.installed && linux.gpuEnabled && linux.glInstalled),
            onUsage = onUsage,
            toolsEnabled = !talk,
        )
    }


    /** Runs on the agent's worker thread: shows the recording window and waits for the video. */
    private fun record(html: File, out: File, seconds: Int, fps: Int): dev.opencrow.agent.RecordResult = kotlinx.coroutines.runBlocking {
        val req = RecordRequest(html, out, seconds, fps)
        // In the background, record in a small floating preview when allowed; otherwise on screen.
        var removePreview: (() -> Unit)? = null
        withContext(Dispatchers.Main) {
            activity = "Recording ${html.name}"
            if (!appVisible && android.provider.Settings.canDrawOverlays(ctx)) {
                removePreview = runCatching { BackgroundRecorder.show(ctx, req, this@MainViewModel) }.getOrNull()
            }
            if (removePreview == null) recording = req
        }
        val r = kotlinx.coroutines.withTimeoutOrNull((seconds + 60) * 1000L) { req.result.await() }
            ?: dev.opencrow.agent.RecordResult(null, null, 0, 0,
                "timed out; OpenCrow has to be open on screen while it records (or allow 'Record in the background' in Settings)")
        withContext(Dispatchers.Main) { removePreview?.invoke(); if (recording === req) recording = null }
        r
    }

    fun finishRecording(req: RecordRequest, r: dev.opencrow.agent.RecordResult) { req.result.complete(r) }

    /** Gives the open chat the newest tools; costs one cache miss on the next message. */
    fun refreshChatTools() {
        if (running) return
        agent?.refreshTools()
        notice = "This chat now has the latest tools. The next message re-reads the chat once without the cache."
    }

    // ---------- chat ----------

    private suspend fun approve(call: ToolCall, workspace: Workspace): Boolean {
        if (settings.fullAccess) return true
        val args = runCatching { Json.parseToJsonElement(call.function.arguments).jsonObject }.getOrNull()
        // Every path the call writes to; apply_patch can name several.
        val paths = buildList {
            listOf("file_path", "path", "save_to").forEach { k -> args?.get(k)?.jsonPrimitive?.contentOrNull?.let(::add) }
            if (call.function.name == "apply_patch") {
                val patch = args?.get("input")?.jsonPrimitive?.contentOrNull.orEmpty()
                Regex("(?m)^\\*\\*\\* (?:Add File|Update File|Delete File|Move to): (.+)$").findAll(patch).forEach { add(it.groupValues[1].trim()) }
            }
        }
        val outside = paths.any { !workspace.isInsideProject(it) }
        val auto = when (call.function.name) {
            "write_file", "edit_file", "write", "edit", "apply_patch" -> settings.autoApproveWrites && !outside
            "run_shell", "bash", "linux" -> settings.autoApproveShell
            "github_clone" -> settings.autoApproveWrites
            "fetch", "web_fetch" -> settings.autoApproveWrites && !outside
            "record_html", "encode_video" -> settings.autoApproveWrites
            // Changes GitHub or installs code: always ask.
            "github_api", "github_push", "create_plugin", "install_plugin" -> false
            "plugins" -> true
            // Plugins are shell scripts: same rule as shell commands.
            else -> settings.autoApproveShell
        }
        if (auto) return true
        val answer = CompletableDeferred<Boolean>()
        withContext(Dispatchers.Main) { pending = PendingApproval(call, outside, answer) }
        return answer.await().also { withContext(Dispatchers.Main) { pending = null } }
    }

    fun answerApproval(ok: Boolean, alwaysShell: Boolean = false) {
        if (ok && alwaysShell && !onPc) saveSettings(settings.copy(autoApproveShell = true), null)
        pending?.answer?.complete(ok)
    }

    /** Images picked for the next message: saved in the project and encoded for the model. */
    data class PendingImage(val file: File, val dataUrl: String)
    val pendingImages = mutableStateListOf<PendingImage>()
    var addingImages by mutableStateOf(false); private set

    fun addImages(uris: List<android.net.Uri>) {
        val root = workspaceDir ?: if (onPc) File(ctx.cacheDir, "pc").apply { mkdirs() } else return
        if (uris.isEmpty()) return
        addingImages = true
        viewModelScope.launch {
            val added = withContext(Dispatchers.IO) {
                uris.take(4 - pendingImages.size).mapNotNull { uri ->
                    runCatching {
                        val dir = File(root, "attachments").apply { mkdirs() }
                        val name = (uri.lastPathSegment?.substringAfterLast('/')?.replace(Regex("[^A-Za-z0-9._-]"), "_") ?: "image")
                            .let { if (it.contains('.')) it else "$it.jpg" }
                        var f = File(dir, name); var n = 1
                        while (f.exists()) f = File(dir, "${File(name).nameWithoutExtension}-${n++}.${File(name).extension}")
                        ctx.contentResolver.openInputStream(uri)!!.use { input -> f.outputStream().use { input.copyTo(it) } }
                        val img = AndroidImageEncoder.encode(f) ?: return@runCatching null
                        PendingImage(f, "data:${img.mime};base64," + android.util.Base64.encodeToString(img.bytes, android.util.Base64.NO_WRAP))
                    }.getOrNull()
                }
            }
            pendingImages += added
            if (added.size < uris.size) notice = "Some images couldn't be added (at most 4, as JPEG, PNG, GIF or WebP)."
            addingImages = false
        }
    }

    fun removePendingImage(p: PendingImage) { pendingImages.remove(p) }

    /** Any other files: copied into the project's attachments/ folder and named in the message. */
    val pendingFiles = mutableStateListOf<File>()

    fun addFiles(uris: List<android.net.Uri>) {
        if (onPc) { notice = "Files can't be sent to the PC yet. Images work; for anything else, put the file in the PC's project folder."; return }
        val root = workspaceDir ?: return
        if (uris.isEmpty()) return
        addingImages = true
        viewModelScope.launch {
            val failed = mutableListOf<String>()
            val added = withContext(Dispatchers.IO) {
                uris.take(10).mapNotNull { uri ->
                    val name = displayName(uri)
                    runCatching {
                        val size = ctx.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.SIZE), null, null, null)?.use { c -> if (c.moveToFirst()) c.getLong(0) else -1L } ?: -1L
                        if (size > 200L * 1024 * 1024) error("over 200 MB")
                        val dir = File(root, "attachments").apply { mkdirs() }
                        var f = File(dir, name); var n = 1
                        while (f.exists()) f = File(dir, "${File(name).nameWithoutExtension}-${n++}" + File(name).extension.let { if (it.isEmpty()) "" else ".$it" })
                        ctx.contentResolver.openInputStream(uri)!!.use { input -> f.outputStream().use { input.copyTo(it) } }
                        f
                    }.onFailure { failed += name }.getOrNull()
                }
            }
            pendingFiles += added
            if (failed.isNotEmpty()) notice = "Couldn't add: ${failed.joinToString()} (files over 200 MB can't be attached)."
            addingImages = false
        }
    }

    fun removePendingFile(f: File) { pendingFiles.remove(f) }

    private fun displayName(uri: android.net.Uri): String {
        val raw = runCatching {
            ctx.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "file"
        return raw.replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001f]"), "_").trim().ifEmpty { "file" }.take(120)
    }

    /** Talk chats have no tools, so small text files go into the message itself. */
    private fun inlineText(f: File): String? {
        val textExt = setOf("txt", "md", "csv", "tsv", "json", "xml", "yaml", "yml", "toml", "ini", "log", "html", "htm", "css", "js", "ts",
            "kt", "kts", "java", "py", "rb", "go", "rs", "c", "h", "cpp", "hpp", "cs", "swift", "sh", "bat", "sql", "gradle", "properties", "srt")
        if (f.extension.lowercase() !in textExt || f.length() > 60_000) return null
        return runCatching { f.readText() }.getOrNull()
    }

    fun queue(text: String) {
        val t = text.trim()
        if (t.isEmpty()) return
        if (running) { queued += t; agent?.inbox?.add(t) } else send(t)
    }

    fun unqueue(i: Int) {
        val t = queued.getOrNull(i) ?: return
        queued.removeAt(i)
        agent?.inbox?.remove(t)
    }

    fun send(text: String) {
        if (onPc) { pcSend(text); return }
        val a = agent ?: return
        val s = store ?: return
        if ((text.isBlank() && pendingImages.isEmpty() && pendingFiles.isEmpty()) || running || addingImages) return
        stoppedByUser = false

        val model = pickModel(text, pendingImages.isNotEmpty())
        if (ModelIds.isDeepSeek(model) && !hasApiKey) { error = "Add your DeepSeek API key in Settings > Providers."; return }
        ModelIds.provider(model)?.let { p ->
            if (providers.none { it.id == p }) { error = "The provider for ${ModelIds.short(model)} isn't set up. Add it in Settings > Providers."; return }
        }
        if (pendingImages.isNotEmpty() && !canSee(model)) {
            error = "DeepSeek V4 Pro can't see images. Switch to Flash (or another model that can) to send them."
            return
        }
        currentModel = model
        val images = pendingImages.toList()
        val root = workspaceDir
        // Say where the files are, so the agent can also work with them (edit, put in a page, record...).
        val files = pendingFiles.toList()
        val attached = images.map { it.file } + files
        val note = if (attached.isEmpty()) "" else "\n\n[Attached: " + attached.joinToString(", ") { root?.let { r -> it.relativeTo(r).path } ?: it.name } + "]" +
            // Talk chats can't open files: include small text files' contents.
            if (chatMode == "talk") files.joinToString("") { f -> inlineText(f)?.let { "\n\n--- ${f.name} ---\n$it" } ?: "" } else ""
        pendingImages.clear(); pendingFiles.clear()
        running = true; error = null; notice = null; streamingText = ""; streamingReasoning = ""; activity = "Thinking"
        turnStartedAt = System.currentTimeMillis()
        AgentService.start(ctx, "Working on ${project ?: "your project"}")
        viewModelScope.launch {
            a.send(text.trim().ifEmpty { if (images.isNotEmpty()) "(image)" else "(file)" } + note, images.map { it.dataUrl }) { e -> viewModelScope.launch(Dispatchers.Main) { onEvent(e, s) } }
        }
    }

    private fun onEvent(e: AgentEvent, s: ConversationStore) {
        when (e) {
            is AgentEvent.TextDelta -> { streamingText += e.text; activity = null }
            is AgentEvent.ReasoningDelta -> { streamingReasoning += e.text; if (streamingText.isEmpty()) activity = "Thinking" }
            is AgentEvent.ToolStarted -> {
                syncMessages(s); activity = toolLabel(e.name)
                liveCallId = e.callId; liveStartedAt = System.currentTimeMillis(); liveOutput = ""
            }
            is AgentEvent.ToolOutput -> if (e.callId == liveCallId) liveOutput = (liveOutput + e.chunk).takeLast(6000)
            is AgentEvent.ToolFinished -> { syncMessages(s); activity = "Thinking"; if (e.callId == liveCallId) { liveCallId = null; liveOutput = "" } }
            is AgentEvent.StepCompleted -> {
                val ordinal = (messages.count { it.role == "user" } - 1).coerceAtLeast(0)
                val prev = turnUsage[ordinal]
                turnUsage[ordinal] = TurnUsage(
                    seconds = (System.currentTimeMillis() - turnStartedAt) / 1000,
                    usage = (prev?.usage ?: Usage.ZERO) + e.record.usage,
                    costUsd = (prev?.costUsd ?: 0.0) + e.record.costUsd,
                    requests = (prev?.requests ?: 0) + 1,
                )
                syncMessages(s); refreshCost(); refreshChatStats()
            }
            is AgentEvent.Compacted -> {
                // History was rewritten once: turn numbers shifted, so per-turn costs no longer line up.
                turnUsage.clear(); saveTurnUsage()
                syncMessages(s, force = true)
                notice = if (e.summarised) "This chat got very long, so older messages were summarized to keep it going."
                else "Large old tool outputs were trimmed to keep this chat going."
            }
            is AgentEvent.Retrying -> {
                streamingText = ""; streamingReasoning = ""
                activity = "Connection dropped, retrying (${e.attempt}/${e.maxAttempts})"
            }
            is AgentEvent.Warning -> notice = when (val v = e.verdict) {
                is BudgetVerdict.Warn -> "You've used %.0f%% of your spending limit.".format(v.spentUsd / v.limitUsd * 100)
                is BudgetVerdict.CacheBroken -> "Cache hit rate is only %.0f%% in this chat. Starting a new chat may help.".format(v.hitRate * 100)
                else -> null
            }
            is AgentEvent.Failed -> error = e.message
            is AgentEvent.UserMessageAdded -> { e.texts.forEach { queued.remove(it) }; syncMessages(s) }
            AgentEvent.Finished -> {
                syncMessages(s, force = true)
                val ordinal = messages.count { it.role == "user" } - 1
                if (ordinal >= 0) {
                    val secs = ((System.currentTimeMillis() - turnStartedAt) / 1000).coerceAtLeast(1)
                    turnUsage[ordinal] = (turnUsage[ordinal] ?: TurnUsage(0, Usage.ZERO, 0.0, 0)).copy(seconds = secs)
                    saveTurnUsage()
                }
                maybeTitleChat()
                refreshPlugins()
                running = false; activity = null; streamingText = ""; streamingReasoning = ""
                refreshChatStats()
                // Anything still queued (sent while the final answer streamed) goes next, unless stopped.
                agent?.inbox?.clear()
                if (queued.isNotEmpty()) {
                    val next = queued.joinToString("\n\n"); queued.clear()
                    if (stoppedByUser) restoreInput = next
                    else { send(next); if (running) return }
                }
                AgentService.stop(ctx)
                if (!appVisible) {
                    val last = messages.lastOrNull { it.role == "assistant" && !it.content.isNullOrBlank() }?.content
                    AgentService.notifyDone(ctx, if (error != null) "OpenCrow stopped" else "OpenCrow finished", error ?: last ?: "Task done")
                }
            }
        }
    }

    private fun toolLabel(name: String) = when (name) {
        "read_file", "read" -> "Reading a file"
        "write_file", "write" -> "Writing a file"
        "edit_file", "edit" -> "Editing a file"
        "apply_patch" -> "Applying changes"
        "list_dir", "glob" -> "Finding files"
        "search", "grep" -> "Searching"
        "run_shell", "bash" -> "Running a command"
        "fetch", "web_fetch" -> "Fetching from the web"
        "view_image", "read_image" -> "Looking at an image"
        "subagent" -> "Working with a subagent"
        "present" -> "Handing over files"
        "linux" -> "Running in Linux"
        "record_html" -> "Recording a video"
        "encode_video" -> "Encoding a video"
        "screen" -> "Using the screen"
        "github_api", "github_clone", "github_push" -> "Talking to GitHub"
        "create_plugin" -> "Creating a plugin"
        else -> if (name.startsWith("mcp__")) "Using ${name.removePrefix("mcp__").substringBefore("__")}" else "Running plugin $name"
    }

    private fun syncMessages(s: ConversationStore, force: Boolean = false) {
        val all = s.messages()
        if (force || all.size != messages.size) {
            messages.clear(); messages += all; streamingText = ""; streamingReasoning = ""
        }
    }

    fun stop() {
        stoppedByUser = true
        if (onPc) { pcStop(); return }
        recording?.let { finishRecording(it, dev.opencrow.agent.RecordResult(null, null, 0, 0, "stopped by the user")) }
        subagents?.stop(); agent?.stop(); pending?.answer?.complete(false)
    }


    /** `ordinal,seconds,hit,miss,output,costUsd,requests` per line, in the chat's folder. */
    private fun turnsFile(): File? = chatDir?.let { File(it, "turns.csv") }

    private fun loadTurnUsage() {
        turnUsage.clear()
        turnsFile()?.takeIf { it.exists() }?.readLines()?.forEach { line ->
            val p = line.split(',')
            if (p.size == 7) runCatching {
                turnUsage[p[0].toInt()] = TurnUsage(p[1].toLong(), Usage(p[2].toLong(), p[3].toLong(), p[4].toLong()), p[5].toDouble(), p[6].toInt())
            }
        }
    }

    private fun saveTurnUsage() {
        val f = turnsFile() ?: return
        runCatching {
            f.writeText(turnUsage.entries.sortedBy { it.key }.joinToString("") { (k, t) ->
                "$k,${t.seconds},${t.usage.cacheHitTokens},${t.usage.cacheMissTokens},${t.usage.outputTokens},${t.costUsd},${t.requests}\n"
            })
        }
    }

    fun setThinking(level: String) {
        if (running) return
        if (onPc) pcSetEffort(level) else saveSettings(settings.copy(thinking = level), null)
    }

    /** Opens an HTML file (absolute or relative to the project) in the in-app browser. */
    fun openPreview(path: String) {
        val root = workspaceDir ?: return
        val f = File(path).let { if (it.isAbsolute) it else File(root, path) }
        if (!f.isFile) { error = "Can't preview $path: file not found."; return }
        previewReturn = screen
        previewFile = f
        screen = Screen.Preview
    }

    /** A previewed page saved a file: let the file list and chat notice it. */
    fun refreshAfterDownload() { notice = "Saved a download into this project's downloads folder. The agent can use it now." }

    // ---------- Linux environment ----------

    fun installLinux() {
        if (linuxProgress != null) return
        linuxProgress = "Starting…"
        viewModelScope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching { linux.install { msg -> viewModelScope.launch(Dispatchers.Main) { linuxProgress = msg } } }
            }
            linuxProgress = null
            linuxInstalled = linux.installed
            linuxSize = withContext(Dispatchers.IO) { linux.sizeBytes() }
            r.onFailure { error = "Linux setup failed: ${it.message}" }
            r.onSuccess { notice = "Linux is ready. New chats get the linux tool (use Refresh tools for this chat)." }
            if (!running) project?.let { n -> store?.let { agent = buildAgent(n, it) } }
        }
    }

    fun removeLinux() {
        if (running) return
        viewModelScope.launch {
            withContext(Dispatchers.IO) { linux.remove() }
            linuxInstalled = false; linuxSize = 0
            project?.let { n -> store?.let { agent = buildAgent(n, it) } }
        }
    }

    var gpuEnabled by mutableStateOf(linux.gpuEnabled); private set
    var gpuStatus by mutableStateOf<String?>(null); private set

    /** Turning GPU mode on downloads OpenCrow's GPU driver the first time, then tests it. */
    fun setGpu(on: Boolean) {
        linux.gpuEnabled = on; gpuEnabled = linux.gpuEnabled; gpuStatus = null
        if (on && !linux.glInstalled) {
            gpuStatus = "Installing the GPU driver…"
            viewModelScope.launch {
                val err = withContext(Dispatchers.IO) {
                    runCatching { linux.installGl { msg -> viewModelScope.launch(Dispatchers.Main) { gpuStatus = msg } } }.exceptionOrNull()
                }
                if (err != null) { gpuStatus = "Error: ${err.message}"; linux.gpuEnabled = false; gpuEnabled = false }
                else testGpu()
            }
        } else if (on) testGpu()
    }

    /** Starts the GPU server and asks OpenGL in Linux which renderer it gets. */
    fun testGpu() {
        gpuStatus = "Testing…"
        viewModelScope.launch {
            gpuStatus = withContext(Dispatchers.IO) {
                // The driver lives inside Linux, so removing or reinstalling Linux removes it too.
                if (!linux.glInstalled) {
                    withContext(Dispatchers.Main) { gpuStatus = "Installing the GPU driver…" }
                    runCatching { linux.installGl { msg -> viewModelScope.launch(Dispatchers.Main) { gpuStatus = msg } } }
                        .exceptionOrNull()?.let { return@withContext "Error: couldn't install the GPU driver: ${it.message}" }
                }
                linux.ensureGpu()?.let { return@withContext "Error: $it" }
                val r = linux.run(
                    File(ctx.cacheDir, "linux-test").apply { mkdirs() }, null,
                    "apk add -q mesa-utils >/dev/null 2>&1; EGL_PLATFORM=surfaceless eglinfo -B -p surfaceless 2>&1 | grep -iE 'renderer|core profile version|error|fail' | head -6",
                    600,
                )
                val out = r.text.substringBefore("\n[exit code").trim()
                val log = runCatching { linux.gpuLog.readText().trim().takeLast(500) }.getOrDefault("")
                val line = out.lines().firstOrNull { it.contains("renderer", true) && it.contains("virgl", true) }
                if (line != null) "Working: " + line.substringAfter(":").trim() +
                    (out.lines().firstOrNull { it.contains("core profile version", true) }?.let { " · OpenGL " + it.substringAfter(":").trim() } ?: "")
                else "Error:\n$out" + if (log.isEmpty()) "" else "\n--- server log\n$log"
            }
        }
    }

    fun refreshLinuxSize() { viewModelScope.launch { linuxSize = withContext(Dispatchers.IO) { linux.sizeBytes() } } }

    // ---------- providers and model choice ----------

    /** DeepSeek V4 Pro can't see images; other providers' models are assumed to (the user picks them). */
    private fun canSee(model: String) = model != DeepSeekPricing.PRO

    private val clients = HashMap<String, dev.opencrow.agent.LlmClient>()

    private fun providerClient(id: String): dev.opencrow.agent.LlmClient? {
        val p = providers.firstOrNull { it.id == id } ?: return null
        return clients.getOrPut("${p.id}|${p.baseUrl}") {
            DeepSeekClient(
                apiKey = { providerStore.key(p.id).orEmpty() },
                baseUrl = p.baseUrl,
                dialect = dev.opencrow.agent.Dialect.OPENAI,
                headers = if (p.id == "openrouter") mapOf("HTTP-Referer" to "https://github.com/JAK-cool162/OpenCrow", "X-Title" to "OpenCrow") else emptyMap(),
            )
        }
    }

    /** Every model the user can pick: DeepSeek's two, then each provider's saved models. */
    val allModels: List<String> get() = listOf(DeepSeekPricing.FLASH, DeepSeekPricing.PRO) +
        providers.flatMap { p -> p.models.map { ModelIds.of(p.id, it) } }

    fun modelLabel(id: String) = ModelIds.label(id, providers)

    fun hasPrices(model: String) = pricer.hasPrices(model)

    /**
     * The auto router, when on: the chat stays on the fast model unless a message looks like it
     * needs the smart one, and once a chat has moved up it stays there (switching models throws
     * the prompt cache away, so going back and forth would cost more than it saves).
     */
    private fun pickModel(text: String, hasImages: Boolean): String {
        val s = settings
        if (!s.router) return s.model
        val marker = chatDir?.let { File(it, "router-smart") }
        if (marker?.exists() == true) return s.routerSmart
        val t = text.lowercase()
        val hard = text.length > 600 || ROUTER_HARD.any { it in t } || (hasImages && !canSee(s.routerFast))
        return if (hard) { runCatching { marker?.writeText("1") }; s.routerSmart } else s.routerFast
    }

    fun saveProvider(entry: ProviderEntry, key: String?) {
        val i = providers.indexOfFirst { it.id == entry.id }
        if (i >= 0) providers[i] = entry else providers += entry
        providerStore.save(providers.toList())
        if (!key.isNullOrBlank()) providerStore.setKey(entry.id, key.trim())
        clients.clear()
    }

    fun removeProvider(id: String) {
        providers.removeAll { it.id == id }
        providerStore.save(providers.toList())
        providerStore.setKey(id, null)
        clients.clear()
        if (ModelIds.provider(settings.model) == id) saveSettings(settings.copy(model = DeepSeekPricing.FLASH), null)
    }

    fun providerHasKey(id: String) = providerStore.key(id) != null

    /** Loads the provider's model list; returns an error message or null. */
    suspend fun loadProviderModels(id: String): String? = withContext(Dispatchers.IO) {
        val p = providers.firstOrNull { it.id == id } ?: return@withContext "Save the provider first."
        runCatching { fetchModels(p.baseUrl, providerStore.key(id).orEmpty()) }.fold(
            onSuccess = { list ->
                withContext(Dispatchers.Main) { saveProvider(p.copy(models = list.take(300)), null) }
                if (list.isEmpty()) "The provider returned no models; add model names by hand." else null
            },
            onFailure = { "Couldn't load models: ${it.message}" },
        )
    }

    fun setModel(id: String) { if (!running) { saveSettings(settings.copy(model = id), null); currentModel = id } }

    // ---------- settings ----------

    fun saveSettings(new: AppSettings, apiKey: String?) {
        if (!apiKey.isNullOrBlank()) saveApiKey(apiKey)
        settings = new
        settingsStore.save(new)
        rebuildLedger()
        if (!running) project?.let { name -> store?.let { agent = buildAgent(name, it) } }
    }

    fun resetSpending() {
        usageLog.clear(); rebuildLedger()
        if (!running) project?.let { n -> store?.let { agent = buildAgent(n, it) } }
    }

    private fun rebuildLedger() {
        ledger = CostLedger(pricer)
        usageLog.load().forEach { e -> ledger.record(e.sessionId, e.usage, e.model, e.at, e.requestId) }
        refreshCost()
    }

    private fun refreshCost() {
        cost = CostSummary(ledger.totalUsage(), ledger.totalCostUsd(), ledger.uncachedCostUsd())
    }

    private fun refreshChatStats() {
        val s = store ?: run { chatStats = ChatStats(0, 0, 0, null, 0.0); return }
        val turns = ledger.turnsIncludingChildren(s.sessionId)
        val u = turns.fold(Usage.ZERO) { a, r -> a + r.usage }
        chatStats = ChatStats(
            turns = messages.count { it.role == "user" },
            steps = turns.size,
            tokens = u.inputTokens + u.outputTokens,
            hitRate = if (u.inputTokens > 0) u.cacheHitRate else null,
            costUsd = turns.sumOf { it.costUsd },
            usage = u,
        )
    }

    // ---------- updates ----------

    fun checkForUpdate(silent: Boolean = false) {
        if (update is UpdateState.Checking || update is UpdateState.Downloading) return
        update = UpdateState.Checking
        viewModelScope.launch {
            val current = Updater.currentVersionCode(ctx)
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    Updater.latest()?.takeIf { it.versionCode > current }?.let { latest ->
                        latest to runCatching { Updater.newerThan(current) }.getOrDefault(emptyList()).ifEmpty { listOf(latest) }
                    }
                }
            }
            update = result.fold(
                onSuccess = { r -> if (r != null) UpdateState.Available(r.first, r.second) else if (silent) UpdateState.Idle else UpdateState.UpToDate },
                onFailure = { if (silent) UpdateState.Idle else UpdateState.Failed(it.message ?: "check failed") },
            )
        }
    }

    /** Downloads and installs. Returns false if the install permission is still needed. */
    fun installUpdate(): Boolean {
        val r = (update as? UpdateState.Available)?.release ?: return true
        if (!Permissions.granted(ctx, Perm.Install)) return false
        update = UpdateState.Downloading(0f)
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val apk = Updater.download(ctx, r) { p -> viewModelScope.launch(Dispatchers.Main) { update = UpdateState.Downloading(p) } }
                    Updater.install(ctx, apk)
                }
            }
            update = result.fold(onSuccess = { UpdateState.Installing }, onFailure = { UpdateState.Failed(it.message ?: "update failed") })
        }
        return true
    }

    /** Every recorded request, newest first, with DeepSeek's raw usage where we have it. */
    fun usageEntries(): Pair<List<UsageEntry>, Map<String, String>> = usageLog.load().asReversed() to usageLog.rawById()

    // ---------- GitHub sign-in ----------

    /** The GitHub OAuth app's client ID: pasted in Settings, or built in. Public, not a secret. */
    var githubClientId by mutableStateOf(
        ctx.getSharedPreferences("ui", 0).getString("githubClientId", null) ?: AppSettings.GITHUB_CLIENT_ID,
    ); private set

    val githubAvailable: Boolean get() = githubClientId.isNotBlank()

    /** Returns an error message, or null when saved. */
    fun saveGitHubClientId(raw: String): String? {
        val id = raw.trim()
        if (!Regex("[A-Za-z0-9._-]{16,40}").matches(id)) return "That doesn't look like a Client ID (it starts with Ov23 or Iv1.)."
        ctx.getSharedPreferences("ui", 0).edit().putString("githubClientId", id).apply()
        githubClientId = id
        return null
    }

    fun signInGitHub() {
        if (!githubAvailable || signInJob?.isActive == true) return
        val auth = GitHubAuth(githubClientId)
        githubSignIn = GitHubSignIn.Starting
        signInJob = viewModelScope.launch {
            val code = withContext(Dispatchers.IO) { runCatching { auth.start() } }.getOrElse {
                githubSignIn = GitHubSignIn.Failed(it.message ?: "Couldn't reach GitHub."); return@launch
            }
            githubSignIn = GitHubSignIn.Waiting(code)
            var interval = code.intervalSec
            val deadline = System.currentTimeMillis() + code.expiresInSec * 1000L
            while (System.currentTimeMillis() < deadline) {
                kotlinx.coroutines.delay(interval * 1000L)
                when (val r = withContext(Dispatchers.IO) { runCatching { auth.poll(code) }.getOrElse { GitHubAuth.Poll.Pending } }) {
                    is GitHubAuth.Poll.Token -> {
                        saveGitHubToken(r)
                        githubExpired = false
                        val login = withContext(Dispatchers.IO) { runCatching { auth.login(r.accessToken) }.getOrNull() }
                        githubLogin = login ?: "GitHub account"
                        ctx.getSharedPreferences("ui", 0).edit().putString("githubLogin", githubLogin).apply()
                        githubSignIn = GitHubSignIn.Idle
                        notice = "Signed in to GitHub. GitHub tools are available in new chats."
                        return@launch
                    }
                    GitHubAuth.Poll.Pending -> Unit
                    is GitHubAuth.Poll.SlowDown -> interval += r.addSeconds
                    is GitHubAuth.Poll.Failed -> { githubSignIn = GitHubSignIn.Failed(r.reason); return@launch }
                }
            }
            githubSignIn = GitHubSignIn.Failed("The code expired. Try again.")
        }
    }

    fun cancelGitHubSignIn() { signInJob?.cancel(); githubSignIn = GitHubSignIn.Idle }

    /** True when GitHub rejected the saved sign-in; Settings asks to sign in again. */
    var githubExpired by mutableStateOf(false); private set

    private fun saveGitHubToken(t: GitHubAuth.Poll.Token) {
        githubVault.set(t.accessToken)
        githubRefreshVault.set(t.refreshToken)
        ctx.getSharedPreferences("ui", 0).edit().putLong(
            "githubExpiresAt", t.expiresInSec?.let { System.currentTimeMillis() + it * 1000L } ?: 0L,
        ).apply()
    }

    /** The token for GitHub requests, renewed first when an expiring one is about to run out. */
    @Synchronized
    private fun githubToken(): String? {
        val expiresAt = ctx.getSharedPreferences("ui", 0).getLong("githubExpiresAt", 0L)
        if (expiresAt > 0 && System.currentTimeMillis() > expiresAt - 5 * 60_000) renewGitHub()
        return githubVault.get()
    }

    private fun renewGitHub(): Boolean {
        val refresh = githubRefreshVault.get() ?: return false
        val t = GitHubAuth(githubClientId).refresh(refresh) ?: return false
        saveGitHubToken(t)
        return true
    }

    /** Checks the saved sign-in still works (renewing it if it can); run when Settings opens. */
    fun checkGitHub() {
        if (githubLogin == null) return
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) {
                val auth = GitHubAuth(githubClientId)
                val t = githubToken() ?: return@withContext false
                auth.login(t) != null || (renewGitHub() && githubVault.get()?.let { auth.login(it) } != null)
            }
            githubExpired = !ok
        }
    }

    fun signOutGitHub() {
        githubExpired = false
        githubRefreshVault.set(null)
        ctx.getSharedPreferences("ui", 0).edit().remove("githubExpiresAt").apply()
        githubVault.set(null)
        githubLogin = null
        ctx.getSharedPreferences("ui", 0).edit().remove("githubLogin").apply()
    }

    // ---------- plugins ----------

    fun refreshPlugins() {
        plugins.clear()
        plugins += PluginTools(pluginsDir, Workspace(File(ctx.cacheDir, "plugin-scratch"))).list()
    }

    var pluginInstallStatus by mutableStateOf<String?>(null); private set

    /** Installs a plugin from GitHub (owner/repo or URL) or a .zip URL, from Settings. */
    fun installPlugin(source: String) {
        if (source.isBlank()) return
        pluginInstallStatus = "Installing…"
        viewModelScope.launch {
            val r = withContext(Dispatchers.IO) {
                PluginTools(pluginsDir, Workspace(File(ctx.cacheDir, "plugin-scratch"))).run("install_plugin", kotlinx.serialization.json.buildJsonObject {
                    put("source", kotlinx.serialization.json.JsonPrimitive(source.trim()))
                }.toString())
            }
            pluginInstallStatus = r.text.lineSequence().first()
            refreshPlugins()
        }
    }

    fun setPluginEnabled(name: String, on: Boolean) {
        PluginTools(pluginsDir, Workspace(File(ctx.cacheDir, "plugin-scratch"))).setEnabled(name, on); refreshPlugins()
    }

    fun deletePlugin(name: String) {
        PluginTools(pluginsDir, Workspace(File(ctx.cacheDir, "plugin-scratch"))).delete(name); refreshPlugins()
    }

    val versionName: String get() = Updater.currentVersionName(ctx)
}

/** Words that suggest a message needs the stronger model. */
private val ROUTER_HARD = listOf(
    "refactor", "architecture", "architect", "debug", "why does", "why is", "root cause", "design", "optimi",
    "algorithm", "prove", "security", "review", "migrate", "complex", "performance", "race condition", "deadlock",
)
