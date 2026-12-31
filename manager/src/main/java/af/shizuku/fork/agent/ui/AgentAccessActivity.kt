package af.shizuku.fork.agent.ui

import af.shizuku.core.ui.AppBarActivity
import af.shizuku.fork.agent.ForkAgentModule
import af.shizuku.fork.agent.core.scripts.AgentScriptsPolicy
import af.shizuku.fork.agent.core.tokens.AgentTokenPolicy
import af.shizuku.fork.agent.core.tokens.AgentTokenRecord
import af.shizuku.fork.agent.io.TokenCrypto
import af.shizuku.manager.R
import af.shizuku.manager.databinding.ForkAgentAccessActivityBinding
import af.shizuku.manager.databinding.ForkAgentTokenItemBinding
import android.content.res.ColorStateList
import android.os.Bundle
import android.text.format.DateFormat
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.color.MaterialColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Date

class AgentAccessActivity : AppBarActivity() {
    private lateinit var binding: ForkAgentAccessActivityBinding
    private lateinit var adapter: TokenAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ForkAgentAccessActivityBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val baseBottom = binding.scrollView.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(binding.scrollView) { v, insets ->
            val nav = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            v.updatePadding(bottom = baseBottom + nav.bottom)
            insets
        }

        adapter =
            TokenAdapter(
                onEdit = { record -> showEditDialog(record) },
                onRevoke = { record -> showRevokeDialog(record) },
            )
        binding.tokenList.layoutManager = LinearLayoutManager(this)
        binding.tokenList.adapter = adapter
        binding.createButton.setOnClickListener { showCreateDialog() }
    }

    override fun onPostCreate(savedInstanceState: Bundle?) {
        super.onPostCreate(savedInstanceState)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.setTitle(R.string.fork_agent_title)
    }

    override fun onResume() {
        super.onResume()
        reloadTokens()
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == android.R.id.home) {
            finishAfterTransition()
            return true
        }
        return super.onOptionsItemSelected(item)
    }

    private fun reloadTokens() {
        val env = ForkAgentModule.runtime(this)
        val sorted =
            env.tokenStore.load().sortedWith(
                compareByDescending<AgentTokenRecord> { it.isActive }
                    .thenByDescending { it.createdAtMs },
            )
        binding.emptyView.isVisible = sorted.isEmpty()
        adapter.submit(sorted)
    }

    private fun showCreateDialog() {
        AgentTokenDialogs.showCreateOrEdit(
            context = this,
            existing = null,
        ) { name, permissions ->
            val env = ForkAgentModule.runtime(this)
            val rawToken = TokenCrypto.generateRawToken()
            val tokenHash = TokenCrypto.sha256Hex(rawToken)
            val id = TokenCrypto.generateId()
            val now = env.clockMs()
            env.tokenStore.update { current ->
                AgentTokenPolicy.createToken(current, id, name, tokenHash, permissions, now)
            }
            env.auditLog.log(name, "Agent token created (settings=${permissions.settings}, scripts=${permissions.scripts})")
            reloadTokens()
            AgentTokenDialogs.showCreatedOnce(this, name, rawToken, permissions)
        }
    }

    private fun showEditDialog(record: AgentTokenRecord) {
        AgentTokenDialogs.showCreateOrEdit(
            context = this,
            existing = record,
        ) { name, permissions ->
            val env = ForkAgentModule.runtime(this)
            env.tokenStore.update { current ->
                val renamed = if (name != record.name) AgentTokenPolicy.renameToken(current, record.id, name) else current
                AgentTokenPolicy.updatePermissions(renamed, record.id, permissions)
            }
            env.auditLog.log(name, "Agent token updated (settings=${permissions.settings}, scripts=${permissions.scripts})")
            reloadTokens()
        }
    }

    private fun showRevokeDialog(record: AgentTokenRecord) {
        val env = ForkAgentModule.runtime(this)
        lifecycleScope.launch {
            val associatedAutoRun =
                withContext(Dispatchers.IO) {
                    val scripts = runCatching { env.scriptsAdapter.getAllScripts() }.getOrDefault(emptyList())
                    val meta = env.scriptsAdapter.loadMeta()
                    AgentScriptsPolicy
                        .scriptsAssociatedWithToken(record.id, scripts, meta)
                        .filter { it.autoRun }
                }

            AgentTokenDialogs.showRevoke(
                context = this@AgentAccessActivity,
                record = record,
                associatedAutoRunScripts = associatedAutoRun,
            ) { disableScripts ->
                lifecycleScope.launch {
                    val now = env.clockMs()
                    withContext(Dispatchers.IO) {
                        env.tokenStore.update { current ->
                            AgentTokenPolicy.revokeToken(current, record.id, now)
                        }
                        if (disableScripts && associatedAutoRun.isNotEmpty()) {
                            for (script in associatedAutoRun) {
                                env.scriptsAdapter.saveScript(script.id, script.title, script.script, false)
                            }
                        }
                    }
                    env.auditLog.log(
                        record.name,
                        "Agent token revoked (disabledAutoRunScripts=${if (disableScripts) associatedAutoRun.size else 0})",
                    )
                    Toast.makeText(this@AgentAccessActivity, R.string.fork_agent_revoked_toast, Toast.LENGTH_SHORT).show()
                    reloadTokens()
                }
            }
        }
    }

    private inner class TokenAdapter(
        private val onEdit: (AgentTokenRecord) -> Unit,
        private val onRevoke: (AgentTokenRecord) -> Unit,
    ) : RecyclerView.Adapter<TokenAdapter.Holder>() {
        private var items: List<AgentTokenRecord> = emptyList()

        fun submit(newItems: List<AgentTokenRecord>) {
            items = newItems
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(
            parent: ViewGroup,
            viewType: Int,
        ): Holder =
            Holder(
                ForkAgentTokenItemBinding.inflate(LayoutInflater.from(parent.context), parent, false),
            )

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(
            holder: Holder,
            position: Int,
        ) = holder.bind(items[position])

        inner class Holder(
            private val itemBinding: ForkAgentTokenItemBinding,
        ) : RecyclerView.ViewHolder(itemBinding.root) {
            fun bind(record: AgentTokenRecord) {
                val ctx = itemBinding.root.context
                val active = record.isActive
                val elevated =
                    active &&
                        (record.permissions.settings.canEnablePrivileged || record.permissions.scripts.canAccess)

                itemBinding.tokenName.text = record.name
                itemBinding.revokedBadge.isVisible = !active
                itemBinding.actionsRow.isVisible = active
                itemBinding.root.alpha = if (active) 1f else 0.6f

                val settingsText = ctx.getString(ForkAgentModule.settingsLabelRes(record.permissions.settings))
                val scriptsText =
                    ctx.getString(
                        if (record.permissions.scripts.canAccess) R.string.fork_agent_scripts_on else R.string.fork_agent_scripts_off,
                    )
                itemBinding.permissionsSummary.text = "$settingsText · $scriptsText"

                val dateFmt = DateFormat.getMediumDateFormat(ctx)
                val created = dateFmt.format(Date(record.createdAtMs))
                val lastUsed =
                    record.lastUsedAtMs?.let { dateFmt.format(Date(it)) }
                        ?: ctx.getString(R.string.fork_agent_never_used)
                itemBinding.datesSummary.text = ctx.getString(R.string.fork_agent_dates, created, lastUsed)

                val iconRes = if (elevated) R.drawable.ic_warning_24 else R.drawable.ic_shield_24
                val iconTintAttr =
                    if (elevated) {
                        androidx.appcompat.R.attr.colorError
                    } else {
                        androidx.appcompat.R.attr.colorPrimary
                    }
                itemBinding.statusIcon.setImageResource(iconRes)
                itemBinding.statusIcon.imageTintList =
                    ColorStateList.valueOf(MaterialColors.getColor(itemBinding.statusIcon, iconTintAttr))

                itemBinding.editButton.setOnClickListener { onEdit(record) }
                itemBinding.revokeButton.setOnClickListener { onRevoke(record) }
            }
        }
    }
}
