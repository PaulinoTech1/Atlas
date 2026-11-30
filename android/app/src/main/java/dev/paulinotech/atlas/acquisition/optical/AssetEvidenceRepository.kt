package dev.paulinotech.atlas.acquisition.optical

import android.content.Context
import dev.paulinotech.atlas.acquisition.optical.model.AssetHistoryEntry
import dev.paulinotech.atlas.acquisition.optical.model.AssociationState
import dev.paulinotech.atlas.acquisition.optical.model.HardwareCategory
import dev.paulinotech.atlas.acquisition.optical.model.PhysicalAsset
import dev.paulinotech.atlas.acquisition.optical.model.ProvenanceState
import dev.paulinotech.atlas.security.AtlasSecurityGuards
import dev.paulinotech.atlas.security.TitanFileEnvelope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.File

/**
 * Hardware-encrypted (Titan M2 StrongBox/TEE AES-256-GCM via [TitanFileEnvelope]) persistent
 * Optical Asset Intelligence inventory repository.
 *
 * Security invariants:
 * - Fail-closed: NEVER silently degrades to plaintext storage and NEVER overwrites a corrupt encrypted file.
 * - Explicit JSON serialization (no reflection/plugin pitfalls).
 * - Redacted-by-default export helper; unredacted export gated behind fresh biometric authentication.
 * - Secure deletion via [AtlasSecurityGuards.secureDeleteFile].
 */
class AssetEvidenceRepository(
    private val storageFile: File,
    private val encryptedReader: (File) -> String?,
    private val encryptedWriter: (File, String) -> Unit
) {
    constructor(context: Context) : this(
        storageFile = File(context.applicationContext.filesDir, INVENTORY_FILE),
        encryptedReader = { f -> TitanFileEnvelope.readTextWithLegacyMigration(context.applicationContext, f) },
        encryptedWriter = { f, text -> TitanFileEnvelope.writeEncryptedText(context.applicationContext, f, text) }
    )

    @Volatile
    var storageReadOnly: Boolean = false
        private set

    @Volatile
    var lastStorageError: String? = null
        private set

    fun loadAll(): List<PhysicalAsset> {
        return try {
            val raw = encryptedReader(storageFile)
            storageReadOnly = false
            lastStorageError = null
            if (raw.isNullOrBlank()) emptyList() else decodeAssets(raw)
        } catch (e: Exception) {
            // Fail closed: lock read-only so existing encrypted inventory on disk is preserved untouched!
            storageReadOnly = true
            lastStorageError = "Encrypted OAI inventory unreadable (${e.message ?: e.javaClass.simpleName}); read-only mode active to preserve existing data."
            emptyList()
        }
    }

    fun saveAll(assets: List<PhysicalAsset>): Boolean {
        if (storageReadOnly) {
            lastStorageError = "Refusing to overwrite unreadable encrypted OAI inventory file."
            return false
        }
        return try {
            val bounded = assets.take(OpticalSecurityPolicy.MAX_INVENTORY_ASSETS)
            val json = encodeAssets(bounded)
            encryptedWriter(storageFile, json)
            lastStorageError = null
            true
        } catch (e: Exception) {
            lastStorageError = "Encrypted OAI save failed (no plaintext fallback): ${e.message ?: e.javaClass.simpleName}"
            false
        }
    }

    fun secureClearAll() {
        AtlasSecurityGuards.secureDeleteFile(storageFile)
        storageReadOnly = false
        lastStorageError = null
        OpticalSecurityPolicy.auditInventoryMutation("OAI_INVENTORY_SHREDDED", "Encrypted OAI inventory overwritten and deleted")
    }

    fun exportInventoryJson(assets: List<PhysicalAsset>, redact: Boolean): String {
        val list = if (redact) assets.map(OpticalSecurityPolicy::redactAssetForExport) else assets
        OpticalSecurityPolicy.auditInventoryMutation(
            if (redact) "OAI_EXPORT_REDACTED" else "OAI_EXPORT_UNREDACTED",
            "Prepared JSON for ${list.size} physical asset(s)"
        )
        return buildJsonObject {
            put("schema", JsonPrimitive("atlas-oai-inventory-v1"))
            put("identifiersRedacted", JsonPrimitive(redact))
            put("exportedAtMillis", JsonPrimitive(System.currentTimeMillis()))
            put("assetCount", JsonPrimitive(list.size))
            put("assets", encodeAssetsArray(list))
        }.toString()
    }

    companion object {
        const val INVENTORY_FILE = "atlas_oai_inventory.atls1"
        private val jsonParser = Json { ignoreUnknownKeys = true }

        fun encodeAssets(assets: List<PhysicalAsset>): String =
            buildJsonObject {
                put("version", JsonPrimitive(1))
                put("assets", encodeAssetsArray(assets))
            }.toString()

        private fun encodeAssetsArray(assets: List<PhysicalAsset>): JsonArray = buildJsonArray {
            for (a in assets) {
                add(buildJsonObject {
                    put("id", JsonPrimitive(a.atlasAssetId))
                    put("category", JsonPrimitive(a.category.name))
                    put("categoryProvenance", JsonPrimitive(a.categoryProvenance.name))
                    a.manufacturer?.let { put("manufacturer", JsonPrimitive(it)) }
                    a.model?.let { put("model", JsonPrimitive(it)) }
                    a.serialNumber?.let { put("serialNumber", JsonPrimitive(it)) }
                    a.hardwareRevision?.let { put("hardwareRevision", JsonPrimitive(it)) }
                    a.partNumber?.let { put("partNumber", JsonPrimitive(it)) }
                    a.fccId?.let { put("fccId", JsonPrimitive(it)) }
                    a.assetTag?.let { put("assetTag", JsonPrimitive(it)) }
                    put("physicalMacs", buildJsonArray { a.physicalMacs.forEach { add(JsonPrimitive(it)) } })
                    put("observedHostnames", buildJsonArray { a.observedHostnames.forEach { add(JsonPrimitive(it)) } })
                    put("observedIps", buildJsonArray { a.observedIps.forEach { add(JsonPrimitive(it)) } })
                    put("classificationConfidence", JsonPrimitive(a.classificationConfidence))
                    put("ocrConfidence", JsonPrimitive(a.ocrConfidence))
                    put("modelVersion", JsonPrimitive(a.modelVersion))
                    put("inferenceBackend", JsonPrimitive(a.inferenceBackend))
                    put("securityClassification", JsonPrimitive(a.securityClassification))
                    put("operatorNotes", JsonPrimitive(a.operatorNotes))
                    put("firstObservedMillis", JsonPrimitive(a.firstObservedMillis))
                    put("lastObservedMillis", JsonPrimitive(a.lastObservedMillis))
                    put("associatedDigitalIds", buildJsonArray { a.associatedDigitalIds.forEach { add(JsonPrimitive(it)) } })
                    put("associationState", JsonPrimitive(a.associationState.name))
                    a.lastConfirmedDigitalIp?.let { put("lastConfirmedDigitalIp", JsonPrimitive(it)) }
                    put("history", buildJsonArray {
                        a.history.take(OpticalSecurityPolicy.MAX_OBSERVATION_HISTORY_PER_ASSET).forEach { h ->
                            add(buildJsonObject {
                                put("ts", JsonPrimitive(h.timestampMillis))
                                put("type", JsonPrimitive(h.eventType))
                                put("detail", JsonPrimitive(h.detail))
                                h.observedDigitalIp?.let { put("ip", JsonPrimitive(it)) }
                                h.associationState?.let { put("state", JsonPrimitive(it.name)) }
                            })
                        }
                    })
                })
            }
        }

        fun decodeAssets(raw: String): List<PhysicalAsset> {
            val root = jsonParser.parseToJsonElement(raw).jsonObject
            val arr = root["assets"]?.jsonArray ?: return emptyList()
            return arr.mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val cat = obj["category"]?.jsonPrimitive?.contentOrNull
                    ?.let { runCatching { HardwareCategory.valueOf(it) }.getOrNull() }
                    ?: HardwareCategory.UNKNOWN
                val prov = obj["categoryProvenance"]?.jsonPrimitive?.contentOrNull
                    ?.let { runCatching { ProvenanceState.valueOf(it) }.getOrNull() }
                    ?: ProvenanceState.INFERRED
                val assocState = obj["associationState"]?.jsonPrimitive?.contentOrNull
                    ?.let { runCatching { AssociationState.valueOf(it) }.getOrNull() }
                    ?: AssociationState.UNMATCHED
                val history = obj["history"]?.jsonArray?.mapNotNull { he ->
                    val ho = he as? JsonObject ?: return@mapNotNull null
                    AssetHistoryEntry(
                        timestampMillis = ho["ts"]?.jsonPrimitive?.longOrNull ?: 0L,
                        eventType = ho["type"]?.jsonPrimitive?.contentOrNull ?: "EVENT",
                        detail = ho["detail"]?.jsonPrimitive?.contentOrNull ?: "",
                        observedDigitalIp = ho["ip"]?.jsonPrimitive?.contentOrNull,
                        associationState = ho["state"]?.jsonPrimitive?.contentOrNull
                            ?.let { runCatching { AssociationState.valueOf(it) }.getOrNull() }
                    )
                }.orEmpty()
                PhysicalAsset(
                    atlasAssetId = id,
                    category = cat,
                    categoryProvenance = prov,
                    manufacturer = obj["manufacturer"]?.jsonPrimitive?.contentOrNull,
                    model = obj["model"]?.jsonPrimitive?.contentOrNull,
                    serialNumber = obj["serialNumber"]?.jsonPrimitive?.contentOrNull,
                    hardwareRevision = obj["hardwareRevision"]?.jsonPrimitive?.contentOrNull,
                    partNumber = obj["partNumber"]?.jsonPrimitive?.contentOrNull,
                    fccId = obj["fccId"]?.jsonPrimitive?.contentOrNull,
                    assetTag = obj["assetTag"]?.jsonPrimitive?.contentOrNull,
                    physicalMacs = obj["physicalMacs"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty(),
                    observedHostnames = obj["observedHostnames"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty(),
                    observedIps = obj["observedIps"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty(),
                    classificationConfidence = obj["classificationConfidence"]?.jsonPrimitive?.floatOrNull ?: 0f,
                    ocrConfidence = obj["ocrConfidence"]?.jsonPrimitive?.floatOrNull ?: 0f,
                    modelVersion = obj["modelVersion"]?.jsonPrimitive?.contentOrNull ?: "",
                    inferenceBackend = obj["inferenceBackend"]?.jsonPrimitive?.contentOrNull ?: "",
                    securityClassification = obj["securityClassification"]?.jsonPrimitive?.contentOrNull ?: "INTERNAL_INFRASTRUCTURE",
                    operatorNotes = obj["operatorNotes"]?.jsonPrimitive?.contentOrNull ?: "",
                    firstObservedMillis = obj["firstObservedMillis"]?.jsonPrimitive?.longOrNull ?: 0L,
                    lastObservedMillis = obj["lastObservedMillis"]?.jsonPrimitive?.longOrNull ?: 0L,
                    associatedDigitalIds = obj["associatedDigitalIds"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty(),
                    associationState = assocState,
                    lastConfirmedDigitalIp = obj["lastConfirmedDigitalIp"]?.jsonPrimitive?.contentOrNull,
                    history = history
                )
            }
        }
    }
}
