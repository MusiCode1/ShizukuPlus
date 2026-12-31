package af.shizuku.fork.agent.core.scripts

import af.shizuku.fork.agent.core.settings.AgentSettingsProtocol
import af.shizuku.fork.agent.core.tokens.AgentPermissions
import af.shizuku.fork.agent.core.tokens.AgentTokenRecord
import af.shizuku.fork.agent.core.tokens.ScriptsAccess
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AgentScriptsPolicyTest {
    private val token =
        AgentTokenRecord(
            id = "tok-1",
            name = "Automation Agent",
            tokenHash = "a".repeat(64),
            permissions = AgentPermissions(scripts = ScriptsAccess.FREE),
            createdAtMs = 1_000L,
        )

    private val existing =
        listOf(
            ScriptRecord(
                id = 10L,
                title = "Start sshd",
                script = "/data/local/tmp/shizuku-sshd/start.sh",
                autoRun = true,
                createdAtMs = 100L,
                updatedAtMs = 200L,
            ),
        )

    @Test
    fun base64DecoderHandlesStandardUrlSafeUtf8AndRejectsInvalid() {
        assertEquals("echo hi\n", AgentScriptsPolicy.decodeBase64Utf8("ZWNobyBoaQo="))
        assertEquals("echo hi\n", AgentScriptsPolicy.decodeBase64Utf8("ZWNobyBoaQo"))
        assertEquals("שלום", AgentScriptsPolicy.decodeBase64Utf8("16nXnNeV150="))
        assertThrows(IllegalArgumentException::class.java) {
            AgentScriptsPolicy.decodeBase64Utf8("!!!invalid!!!")
        }
        assertThrows(IllegalArgumentException::class.java) {
            AgentScriptsPolicy.decodeBase64Utf8("a")
        }
    }

    @Test
    fun saveCreateAndUpdateProduceAttributionAndPreviousBackup() {
        val createPlan =
            AgentScriptsPolicy.planSave(
                rawId = null,
                rawTitle = "New Script",
                rawScriptBase64 = "ZWNobyAx", // "echo 1"
                rawAutoRun = "true",
                existing = existing,
                token = token,
                nowMs = 5_000L,
            )
        assertTrue(createPlan is SaveScriptPlan.Ready)
        val created = createPlan as SaveScriptPlan.Ready
        assertNull(created.existingId)
        assertFalse(created.isUpdate)
        assertEquals("echo 1", created.script)
        assertTrue(created.autoRun)
        assertNull(created.backupEntry)

        val updatePlan =
            AgentScriptsPolicy.planSave(
                rawId = "10",
                rawTitle = null,
                rawScriptBase64 = "ZWNobyAy", // "echo 2"
                rawAutoRun = null,
                existing = existing,
                token = token,
                nowMs = 6_000L,
            )
        assertTrue(updatePlan is SaveScriptPlan.Ready)
        val updated = updatePlan as SaveScriptPlan.Ready
        assertEquals(10L, updated.existingId)
        assertTrue(updated.isUpdate)
        assertEquals("Start sshd", updated.title)
        assertTrue(updated.autoRun) // preserved when omitted
        assertNotNull(updated.backupEntry)
        assertEquals("/data/local/tmp/shizuku-sshd/start.sh", updated.backupEntry!!.script)
        assertEquals("update", updated.backupEntry!!.reason)

        val meta =
            AgentScriptsPolicy.recordSaveMeta(
                meta = ScriptMetaState(),
                scriptId = 10L,
                isUpdate = true,
                backupEntry = updated.backupEntry,
                token = token,
                nowMs = 6_000L,
            )
        assertEquals(1, meta.backups.size)
        assertEquals(listOf(10L), AgentScriptsPolicy.scriptsAssociatedWithToken("tok-1", existing, meta).map { it.id })
        assertEquals(meta, AgentScriptMetaCodec.decode(AgentScriptMetaCodec.encode(meta)))
    }

    @Test
    fun disableAndDeletePlanBackupsAndValidateErrors() {
        val disable = AgentScriptsPolicy.planDisable("10", null, existing, token, 7_000L)
        assertTrue(disable is DisableScriptPlan.Ready)
        assertTrue((disable as DisableScriptPlan.Ready).changed)
        assertEquals("disable", disable.backupEntry?.reason)

        val delete = AgentScriptsPolicy.planDelete(null, "Start sshd", existing, token, 8_000L)
        assertTrue(delete is DeleteScriptPlan.Ready)
        assertEquals("delete", (delete as DeleteScriptPlan.Ready).backupEntry.reason)

        val missing = AgentScriptsPolicy.planDelete("999", null, existing, token, 8_000L)
        assertTrue(missing is DeleteScriptPlan.Invalid)
        assertEquals(AgentSettingsProtocol.RESULT_BAD_REQUEST, (missing as DeleteScriptPlan.Invalid).reply.resultCode)

        val listReply = AgentScriptsPolicy.buildListReply(existing, ScriptMetaState())
        val listObj = Json.parseToJsonElement(listReply.jsonBody).jsonObject
        assertTrue(listObj["ok"]!!.jsonPrimitive.boolean)
        val first = listObj["scripts"]!!.jsonArray[0].jsonObject
        assertFalse(first.containsKey("script")) // LIST omits body
        assertEquals("Start sshd", first["title"]!!.jsonPrimitive.content)

        val getReply = AgentScriptsPolicy.buildGetReply("10", null, existing, ScriptMetaState())
        val getObj = Json.parseToJsonElement(getReply.jsonBody).jsonObject
        assertEquals("/data/local/tmp/shizuku-sshd/start.sh", getObj["script"]!!.jsonObject["script"]!!.jsonPrimitive.content)
    }
}
