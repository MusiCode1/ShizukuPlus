package af.shizuku.fork.agent.io

import af.shizuku.manager.BuildConfig
import af.shizuku.manager.database.ActivityLogManager

class AuditLogAdapter {
    fun log(
        tokenName: String,
        actionDescription: String,
    ) {
        runCatching {
            ActivityLogManager.log(
                "Agent: $tokenName",
                BuildConfig.APPLICATION_ID,
                actionDescription,
            )
        }
    }
}
