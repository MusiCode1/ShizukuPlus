package af.shizuku.fork.agent.receiver

import af.shizuku.fork.agent.ForkAgentModule
import af.shizuku.fork.agent.core.scripts.AgentScriptsPolicy
import af.shizuku.fork.agent.core.scripts.DeleteScriptPlan
import af.shizuku.fork.agent.core.scripts.DisableScriptPlan
import af.shizuku.fork.agent.core.scripts.SaveScriptPlan
import af.shizuku.fork.agent.core.settings.AgentSettingsProtocol
import af.shizuku.fork.agent.core.settings.ProtocolReply
import af.shizuku.fork.agent.core.tokens.AgentCapability
import af.shizuku.fork.agent.core.tokens.AuthDecision
import af.shizuku.fork.agent.io.AuditLogAdapter
import af.shizuku.fork.agent.io.ScriptsAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

/**
 * Per-agent token-authenticated BroadcastReceiver for managing Shizuku+ startup scripts
 * (`LIST`, `GET`, `SAVE`, `DISABLE`, `DELETE`). Records attribution, previous-version backups,
 * and activity log entries for every mutation.
 */
class AgentScriptsReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        val env = ForkAgentModule.runtime(context)
        val reply = handle(intent, env.authGate, env.scriptsAdapter, env.auditLog, env.clockMs)
        if (reply != null) {
            setResult(reply.resultCode, reply.jsonBody, null)
        }
    }

    internal fun handle(
        intent: Intent,
        authGate: AgentAuthGate,
        scripts: ScriptsAdapter,
        auditLog: AuditLogAdapter,
        clockMs: () -> Long,
    ): ProtocolReply? {
        val capability =
            when (intent.action) {
                AgentScriptsPolicy.ACTION_LIST -> AgentCapability.SCRIPTS_LIST
                AgentScriptsPolicy.ACTION_GET -> AgentCapability.SCRIPTS_GET
                AgentScriptsPolicy.ACTION_SAVE -> AgentCapability.SCRIPTS_SAVE
                AgentScriptsPolicy.ACTION_DISABLE -> AgentCapability.SCRIPTS_DISABLE
                AgentScriptsPolicy.ACTION_DELETE -> AgentCapability.SCRIPTS_DELETE
                else -> {
                    val check = authGate.evaluate(intent, AgentCapability.SCRIPTS_LIST)
                    return when (check) {
                        is AuthDecision.Denied -> AgentSettingsProtocol.refusalForAuth(check.reason)
                        is AuthDecision.Allowed ->
                            AgentSettingsProtocol.errorReply(
                                AgentSettingsProtocol.RESULT_BAD_REQUEST,
                                "unknown_action",
                            )
                    }
                }
            }

        val decision = authGate.evaluate(intent, capability)
        if (decision is AuthDecision.Denied) {
            return AgentSettingsProtocol.refusalForAuth(decision.reason)
        }
        val token = (decision as AuthDecision.Allowed).token

        return try {
            runBlocking(Dispatchers.IO) {
                val all = scripts.getAllScripts()
                val meta = scripts.loadMeta()
                val now = clockMs()
                when (intent.action) {
                    AgentScriptsPolicy.ACTION_LIST ->
                        AgentScriptsPolicy.buildListReply(all, meta)

                    AgentScriptsPolicy.ACTION_GET ->
                        AgentScriptsPolicy.buildGetReply(
                            rawId = intent.getStringExtra(AgentScriptsPolicy.EXTRA_ID),
                            rawTitle = intent.getStringExtra(AgentScriptsPolicy.EXTRA_TITLE),
                            scripts = all,
                            meta = meta,
                        )

                    AgentScriptsPolicy.ACTION_SAVE -> {
                        val plan =
                            AgentScriptsPolicy.planSave(
                                rawId = intent.getStringExtra(AgentScriptsPolicy.EXTRA_ID),
                                rawTitle = intent.getStringExtra(AgentScriptsPolicy.EXTRA_TITLE),
                                rawScriptBase64 = intent.getStringExtra(AgentScriptsPolicy.EXTRA_SCRIPT_BASE64),
                                rawAutoRun = intent.getStringExtra(AgentScriptsPolicy.EXTRA_AUTO_RUN),
                                existing = all,
                                token = token,
                                nowMs = now,
                            )
                        if (plan is SaveScriptPlan.Invalid) return@runBlocking plan.reply
                        val ready = plan as SaveScriptPlan.Ready
                        val savedId = scripts.saveScript(ready.existingId, ready.title, ready.script, ready.autoRun)
                        scripts.updateMeta { currentMeta ->
                            AgentScriptsPolicy.recordSaveMeta(
                                meta = currentMeta,
                                scriptId = savedId,
                                isUpdate = ready.isUpdate,
                                backupEntry = ready.backupEntry,
                                token = token,
                                nowMs = now,
                            )
                        }
                        val verb = if (ready.isUpdate) "updated" else "added"
                        auditLog.log(
                            token.name,
                            "Scripting: agent $verb '${ready.title}' (id=$savedId, autoRun=${ready.autoRun})",
                        )
                        AgentScriptsPolicy.buildSaveReply(
                            id = savedId,
                            title = ready.title,
                            autoRun = ready.autoRun,
                            created = !ready.isUpdate,
                            backedUpPrevious = ready.backupEntry != null,
                        )
                    }

                    AgentScriptsPolicy.ACTION_DISABLE -> {
                        val plan =
                            AgentScriptsPolicy.planDisable(
                                rawId = intent.getStringExtra(AgentScriptsPolicy.EXTRA_ID),
                                rawTitle = intent.getStringExtra(AgentScriptsPolicy.EXTRA_TITLE),
                                existing = all,
                                token = token,
                                nowMs = now,
                            )
                        if (plan is DisableScriptPlan.Invalid) return@runBlocking plan.reply
                        val ready = plan as DisableScriptPlan.Ready
                        if (ready.changed) {
                            scripts.saveScript(ready.target.id, ready.target.title, ready.target.script, false)
                            scripts.updateMeta { currentMeta ->
                                AgentScriptsPolicy.recordSaveMeta(
                                    meta = currentMeta,
                                    scriptId = ready.target.id,
                                    isUpdate = true,
                                    backupEntry = ready.backupEntry,
                                    token = token,
                                    nowMs = now,
                                )
                            }
                            auditLog.log(
                                token.name,
                                "Scripting: agent disabled auto-run for '${ready.target.title}' (id=${ready.target.id})",
                            )
                        }
                        AgentScriptsPolicy.buildDisableReply(
                            id = ready.target.id,
                            title = ready.target.title,
                            changed = ready.changed,
                        )
                    }

                    AgentScriptsPolicy.ACTION_DELETE -> {
                        val plan =
                            AgentScriptsPolicy.planDelete(
                                rawId = intent.getStringExtra(AgentScriptsPolicy.EXTRA_ID),
                                rawTitle = intent.getStringExtra(AgentScriptsPolicy.EXTRA_TITLE),
                                existing = all,
                                token = token,
                                nowMs = now,
                            )
                        if (plan is DeleteScriptPlan.Invalid) return@runBlocking plan.reply
                        val ready = plan as DeleteScriptPlan.Ready
                        scripts.updateMeta { currentMeta ->
                            AgentScriptsPolicy.recordDeleteMeta(currentMeta, ready.target.id, ready.backupEntry)
                        }
                        scripts.deleteScript(ready.target)
                        auditLog.log(
                            token.name,
                            "Scripting: agent deleted '${ready.target.title}' (id=${ready.target.id})",
                        )
                        AgentScriptsPolicy.buildDeleteReply(ready.target.id, ready.target.title)
                    }

                    else ->
                        AgentSettingsProtocol.errorReply(
                            AgentSettingsProtocol.RESULT_BAD_REQUEST,
                            "unknown_action",
                        )
                }
            }
        } catch (e: Exception) {
            AgentSettingsProtocol.errorReply(
                AgentSettingsProtocol.RESULT_ERROR,
                "exception",
                detail = e.javaClass.simpleName,
            )
        }
    }
}
