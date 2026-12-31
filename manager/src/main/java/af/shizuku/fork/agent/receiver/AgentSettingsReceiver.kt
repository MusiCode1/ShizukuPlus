package af.shizuku.fork.agent.receiver

import af.shizuku.fork.agent.ForkAgentModule
import af.shizuku.fork.agent.core.settings.AgentSettingsProtocol
import af.shizuku.fork.agent.core.settings.ProtocolReply
import af.shizuku.fork.agent.core.settings.SetPlan
import af.shizuku.fork.agent.core.tokens.AgentCapability
import af.shizuku.fork.agent.core.tokens.AgentTokenRecord
import af.shizuku.fork.agent.core.tokens.AuthDecision
import af.shizuku.fork.agent.io.AuditLogAdapter
import af.shizuku.fork.agent.io.SettingsAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Per-agent token-authenticated BroadcastReceiver for reading and changing Shizuku+ settings
 * (`LIST`, `GET`, `SET`). Preserves the exact JSON response contract verified by
 * `AgentSettingsContractTest`.
 */
class AgentSettingsReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        val env = ForkAgentModule.runtime(context)
        val reply = handle(context, intent, env.authGate, env.settingsAdapter, env.auditLog)
        if (reply != null) {
            setResult(reply.resultCode, reply.jsonBody, null)
        }
    }

    internal fun handle(
        context: Context,
        intent: Intent,
        authGate: AgentAuthGate,
        settings: SettingsAdapter,
        auditLog: AuditLogAdapter,
    ): ProtocolReply? {
        val capability =
            when (intent.action) {
                AgentSettingsProtocol.ACTION_LIST -> AgentCapability.SETTINGS_LIST
                AgentSettingsProtocol.ACTION_GET -> AgentCapability.SETTINGS_GET
                AgentSettingsProtocol.ACTION_SET -> AgentCapability.SETTINGS_SET
                else -> {
                    val check = authGate.evaluate(intent, AgentCapability.SETTINGS_LIST)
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

        val all =
            settings.readAll()
                ?: return AgentSettingsProtocol.errorReply(
                    AgentSettingsProtocol.RESULT_ERROR,
                    "preferences_unavailable",
                )

        return try {
            when (intent.action) {
                AgentSettingsProtocol.ACTION_LIST ->
                    AgentSettingsProtocol.buildListReply(
                        listableKeys = settings.listableKeys(),
                        privilegedKeys = settings.privilegedKeys(),
                        currentValues = all,
                        level = token.permissions.settings,
                    )

                AgentSettingsProtocol.ACTION_GET ->
                    AgentSettingsProtocol.buildGetReply(
                        rawKey = intent.getStringExtra(AgentSettingsProtocol.EXTRA_KEY),
                        currentValues = all,
                    )

                AgentSettingsProtocol.ACTION_SET ->
                    handleSet(context, intent, all, token, settings, auditLog)

                else ->
                    AgentSettingsProtocol.errorReply(
                        AgentSettingsProtocol.RESULT_BAD_REQUEST,
                        "unknown_action",
                    )
            }
        } catch (e: Exception) {
            AgentSettingsProtocol.errorReply(
                AgentSettingsProtocol.RESULT_ERROR,
                "exception",
                detail = e.javaClass.simpleName,
            )
        }
    }

    private fun handleSet(
        context: Context,
        intent: Intent,
        before: Map<String, Any?>,
        token: AgentTokenRecord,
        settings: SettingsAdapter,
        auditLog: AuditLogAdapter,
    ): ProtocolReply {
        val plan =
            AgentSettingsProtocol.planSet(
                rawKey = intent.getStringExtra(AgentSettingsProtocol.EXTRA_KEY),
                rawValue = intent.getStringExtra(AgentSettingsProtocol.EXTRA_VALUE),
                rawType = intent.getStringExtra(AgentSettingsProtocol.EXTRA_TYPE),
                rawJsonExtra = intent.getStringExtra(AgentSettingsProtocol.EXTRA_JSON),
                before = before,
                level = token.permissions.settings,
            )
        if (plan is SetPlan.Invalid) return plan.reply

        val ready = plan as SetPlan.Ready
        val outcome = settings.importAndApply(context, ready.importPayloadJson, ready.trustPrivileged)
        val changed = ready.targetKeys.filter { outcome.after[it] != before[it] }
        if (changed.isNotEmpty() || outcome.heldBackKeys.isNotEmpty()) {
            val detail =
                buildString {
                    append("Agent settings SET")
                    if (changed.isNotEmpty()) append(" changed=").append(changed.joinToString(","))
                    if (outcome.heldBackKeys.isNotEmpty()) append(" heldBack=").append(outcome.heldBackKeys.joinToString(","))
                }
            auditLog.log(token.name, detail)
        }

        return AgentSettingsProtocol.buildSetReply(
            ok = outcome.ok,
            trustPrivileged = ready.trustPrivileged,
            targetKeys = ready.targetKeys,
            heldBackKeys = outcome.heldBackKeys,
            before = before,
            after = outcome.after,
        )
    }
}
