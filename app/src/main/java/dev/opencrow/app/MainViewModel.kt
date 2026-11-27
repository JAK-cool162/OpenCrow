package dev.opencrow.app

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.opencrow.agent.Agent
import dev.opencrow.agent.AgentEvent
import dev.opencrow.agent.Approver
import dev.opencrow.agent.ChatMessage
import dev.opencrow.agent.ConversationStore
import dev.opencrow.agent.DeepSeekClient
import dev.opencrow.agent.DeepSeekModels
import dev.opencrow.agent.ToolCall
import dev.opencrow.agent.Workspace
import dev.opencrow.cost.BudgetGuard
import dev.opencrow.cost.BudgetVerdict
import dev.opencrow.cost.CostLedger
import dev.opencrow.cost.Usage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

enum class Screen { Projects, Chat, Settings, Files }

data class PendingApproval(val call: ToolCall, val answer: CompletableDeferred<Boolean>)

data class CostSummary(val usage: Usage, val costUsd: Double, val uncachedUsd: Double, val pricesSet: Boolean)

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val vault = KeyVault(app)
    private val settingsStore = SettingsStore(app)
    private val usageLog = UsageLog(File(app.filesDir, "usage.csv"))
    private val projectsRoot = File(app.getExternalFilesDir(null) ?: app.filesDir, "projects").apply { mkdirs() }
    private val conversationsRoot = File(app.filesDir, "conversations").apply { mkdirs() }

    var screen by mutableStateOf(if (vault.get() == null) Screen.Settings else Screen.Projects)
    var settings by mutableStateOf(settingsStore.load()); private set
    var hasApiKey by mutableStateOf(vault.get() != null); private set
    val projects = mutableStateListOf<String>()
    var project by mutableStateOf<String?>(null); private set

    val messages = mutableStateListOf<ChatMessage>()
    var streamingText by mutableStateOf("")
    var running by mutableStateOf(false); private set
    var status by mutableStateOf<String?>(null)
    var pending by mutableStateOf<PendingApproval?>(null); private set
    var cost by mutableStateOf(CostSummary(Usage.ZERO, 0.0, 0.0, false)); private set
    var lastHitRate by mutableStateOf<Double?>(null); private set
    var models by mutableStateOf<List<String>>(emptyList()); private set

    private var ledger = CostLedger(settings.prices)
    private var agent: Agent? = null
    private var store: ConversationStore? = null

    init {
        rebuildLedger()
        refreshProjects()
    }

    val workspaceDir: File? get() = project?.let { File(projectsRoot, it) }

    fun refreshProjects() {
        projects.clear()
        projects += projectsRoot.listFiles().orEmpty().filter { it.isDirectory }.map { it.name }.sorted()
    }

    fun createProject(raw: String): String? {
        val name = raw.trim().replace(Regex("[^A-Za-z0-9._ -]"), "").take(60)
        if (name.isEmpty() || name.startsWith(".")) return "Use letters, numbers, spaces, dots or dashes."
        if (File(projectsRoot, name).exists()) return "A project with that name already exists."
        File(projectsRoot, name).mkdirs()
        refreshProjects()
        openProject(name)
        return null
    }

    fun openProject(name: String) {
        project = name
        val s = ConversationStore(File(conversationsRoot, name))
        store = s
        agent = buildAgent(name, s)
        messages.clear(); messages += s.messages()
        streamingText = ""; status = null; lastHitRate = null
        screen = Screen.Chat
    }

    private fun buildAgent(name: String, s: ConversationStore) = Agent(
        store = s,
        llm = DeepSeekClient(apiKey = { vault.get().orEmpty() }, baseUrl = settings.baseUrl),
        workspace = Workspace(File(projectsRoot, name)),
        ledger = ledger,
        guard = if (settings.pricesSet) BudgetGuard(ledger, settings.limitUsd) else null,
        approver = Approver { call -> approve(call) },
        model = { settings.model },
        systemPrompt = Agent.defaultSystemPrompt(name),
        onUsage = { usageLog.append(it.sessionId, it.usage) },
    )

    private suspend fun approve(call: ToolCall): Boolean {
        val auto = when (call.function.name) {
            "write_file", "edit_file" -> settings.autoApproveWrites
            "run_shell" -> settings.autoApproveShell
            else -> false
        }
        if (auto) return true
        val answer = CompletableDeferred<Boolean>()
        withContext(Dispatchers.Main) { pending = PendingApproval(call, answer) }
        return answer.await().also { withContext(Dispatchers.Main) { pending = null } }
    }

    fun answerApproval(ok: Boolean) { pending?.answer?.complete(ok) }

    fun send(text: String) {
        val a = agent ?: return
        val s = store ?: return
        if (text.isBlank() || running) return
        if (!hasApiKey) { status = "Add your DeepSeek API key in Settings first."; return }
        running = true; status = null; streamingText = ""
        viewModelScope.launch {
            a.send(text.trim()) { e -> viewModelScope.launch(Dispatchers.Main) { onEvent(e, s) } }
        }
    }

    private fun onEvent(e: AgentEvent, s: ConversationStore) {
        when (e) {
            is AgentEvent.TextDelta -> streamingText += e.text
            is AgentEvent.ReasoningDelta -> if (streamingText.isEmpty()) status = "Thinking…"
            is AgentEvent.ToolStarted -> { syncMessages(s); status = "Running ${e.name}…" }
            is AgentEvent.ToolFinished -> { syncMessages(s); status = null }
            is AgentEvent.StepCompleted -> { lastHitRate = e.record.usage.cacheHitRate; syncMessages(s); refreshCost() }
            is AgentEvent.Warning -> status = when (val v = e.verdict) {
                is BudgetVerdict.Warn -> "Warning: spent $%.3f of your $%.2f limit.".format(v.spentUsd, v.limitUsd)
                is BudgetVerdict.CacheBroken -> "Warning: cache hit rate is only %.0f%% in this chat.".format(v.hitRate * 100)
                else -> null
            }
            is AgentEvent.Failed -> status = e.message
            AgentEvent.Finished -> { syncMessages(s); running = false; if (status?.startsWith("Running") == true || status == "Thinking…") status = null }
        }
    }

    private fun syncMessages(s: ConversationStore) {
        val all = s.messages()
        if (all.size != messages.size) { messages.clear(); messages += all; streamingText = "" }
    }

    fun stop() { agent?.stop(); pending?.answer?.complete(false) }

    fun newChat() {
        if (running) return
        val name = project ?: return
        store?.reset()
        openProject(name)
    }

    fun saveSettings(new: AppSettings, apiKey: String?) {
        if (apiKey != null) { vault.set(apiKey); hasApiKey = vault.get() != null }
        settings = new
        settingsStore.save(new)
        rebuildLedger()
        project?.let { name -> store?.let { agent = buildAgent(name, it) } }
    }

    fun resetSpending() { usageLog.clear(); rebuildLedger(); project?.let { n -> store?.let { agent = buildAgent(n, it) } } }

    fun loadModels() {
        val key = vault.get() ?: run { status = "Save an API key first."; return }
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { DeepSeekModels.list(key, settings.baseUrl) } }
            result.onSuccess { models = it }.onFailure { status = "Could not load models: ${it.message}" }
        }
    }

    private fun rebuildLedger() {
        ledger = CostLedger(settings.prices)
        usageLog.load().forEach { (sid, u) -> ledger.record(sid, u) }
        refreshCost()
    }

    private fun refreshCost() {
        cost = CostSummary(ledger.totalUsage(), ledger.totalCostUsd(), ledger.uncachedCostUsd(), settings.pricesSet)
    }
}
