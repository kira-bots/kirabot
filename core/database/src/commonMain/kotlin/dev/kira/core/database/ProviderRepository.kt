package dev.kira.core.database

import dev.kira.core.database.db.Provider_account
import dev.kira.core.database.db.Route
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

private fun Boolean.asIntLong(): Long = if (this) 1L else 0L

/**
 * Provider accounts and routes in the encrypted store (T-R1-PROV-01).
 * Only `secret_ref` is stored here; secrets live exclusively in the platform keystore.
 */
class ProviderRepository internal constructor(private val store: KiraStore) {
    fun createAccount(
        label: String,
        dialect: String,
        authKind: String,
        baseUrl: String,
        allowCleartext: Boolean = false,
        secretRef: String? = null,
        extraHeadersJson: String = "{}",
        enabled: Boolean = true,
        validatedAt: Long? = null,
        id: String? = null,
    ): Provider_account = store.write {
        val accountId = id ?: newId()
        db.providerQueries.insertAccount(
            id = accountId,
            label = label,
            dialect = dialect,
            auth_kind = authKind,
            base_url = baseUrl,
            allow_cleartext = allowCleartext.asIntLong(),
            secret_ref = secretRef,
            extra_headers_json = extraHeadersJson,
            enabled = enabled.asIntLong(),
            validated_at = validatedAt,
            now = now,
            lineage_id = identity.lineageId,
            epoch = identity.epoch,
        )
        event(GLOBAL_SPACE, "provider_account", accountId, "create", buildJsonObject {
            put("dialect", dialect)
            put("auth_kind", authKind)
            put("base_url", baseUrl)
            put("enabled", enabled)
        })
        db.providerQueries.getAccount(accountId).executeAsOne()
    }

    fun getAccount(id: String): Provider_account? = store.db.providerQueries.getAccount(id).executeAsOneOrNull()

    fun listAccounts(): List<Provider_account> = store.db.providerQueries.listAccounts().executeAsList()

    fun renameAccount(id: String, label: String) = store.write {
        requireNotNull(db.providerQueries.getAccount(id).executeAsOneOrNull()) { "no provider_account $id" }
        db.providerQueries.updateAccountLabel(label = label, now = now, id = id)
        event(GLOBAL_SPACE, "provider_account", id, "rename", buildJsonObject { put("label", label) })
    }

    fun setAccountEnabled(id: String, enabled: Boolean) = store.write {
        requireNotNull(db.providerQueries.getAccount(id).executeAsOneOrNull()) { "no provider_account $id" }
        db.providerQueries.updateAccountEnabled(enabled = enabled.asIntLong(), now = now, id = id)
        event(GLOBAL_SPACE, "provider_account", id, if (enabled) "enable" else "disable")
    }

    fun markAccountValidated(id: String, validatedAt: Long) = store.write {
        requireNotNull(db.providerQueries.getAccount(id).executeAsOneOrNull()) { "no provider_account $id" }
        db.providerQueries.markAccountValidated(validated_at = validatedAt, now = now, id = id)
        event(GLOBAL_SPACE, "provider_account", id, "validate", buildJsonObject { put("validated_at", validatedAt) })
    }

    /** Deletes the account and all routes bound to it in one transaction. */
    fun deleteAccount(id: String): Boolean = store.write {
        db.providerQueries.getAccount(id).executeAsOneOrNull() ?: return@write false
        val routes = db.providerQueries.routesForAccount(id).executeAsList()
        db.providerQueries.deleteRoutesForAccount(id)
        routes.forEach { r -> event(GLOBAL_SPACE, "route", r.id, "delete") }
        db.providerQueries.deleteAccount(id)
        event(GLOBAL_SPACE, "provider_account", id, "delete")
        true
    }

    fun createRoute(
        accountId: String,
        modelId: String,
        displayName: String,
        role: String? = null,
        priority: Long = 0,
        enabled: Boolean = true,
        capabilitiesJson: String = "{}",
        optionsJson: String = "{}",
        id: String? = null,
    ): Route = store.write {
        requireNotNull(db.providerQueries.getAccount(accountId).executeAsOneOrNull()) { "no provider_account $accountId" }
        val routeId = id ?: newId()
        db.providerQueries.insertRoute(
            id = routeId,
            account_id = accountId,
            model_id = modelId,
            display_name = displayName,
            role = role,
            priority = priority,
            enabled = enabled.asIntLong(),
            capabilities_json = capabilitiesJson,
            options_json = optionsJson,
            now = now,
            lineage_id = identity.lineageId,
            epoch = identity.epoch,
        )
        event(GLOBAL_SPACE, "route", routeId, "create", buildJsonObject {
            put("account_id", accountId)
            put("model_id", modelId)
            put("role", role)
            put("priority", priority)
        })
        db.providerQueries.getRoute(routeId).executeAsOne()
    }

    fun getRoute(id: String): Route? = store.db.providerQueries.getRoute(id).executeAsOneOrNull()

    fun listRoutes(): List<Route> = store.db.providerQueries.listRoutes().executeAsList()

    fun routesForAccount(accountId: String): List<Route> = store.db.providerQueries.routesForAccount(accountId).executeAsList()

    fun setRouteRoleAndPriority(id: String, role: String?, priority: Long) = store.write {
        requireNotNull(db.providerQueries.getRoute(id).executeAsOneOrNull()) { "no route $id" }
        db.providerQueries.updateRouteRoleAndPriority(role = role, priority = priority, now = now, id = id)
        event(GLOBAL_SPACE, "route", id, "update", buildJsonObject {
            put("role", role)
            put("priority", priority)
        })
    }

    fun setRouteEnabled(id: String, enabled: Boolean) = store.write {
        requireNotNull(db.providerQueries.getRoute(id).executeAsOneOrNull()) { "no route $id" }
        db.providerQueries.updateRouteEnabled(enabled = enabled.asIntLong(), now = now, id = id)
        event(GLOBAL_SPACE, "route", id, if (enabled) "enable" else "disable")
    }

    fun deleteRoute(id: String): Boolean = store.write {
        db.providerQueries.getRoute(id).executeAsOneOrNull() ?: return@write false
        db.providerQueries.deleteRoute(id)
        event(GLOBAL_SPACE, "route", id, "delete")
        true
    }

    companion object {
        const val GLOBAL_SPACE = "*"
    }
}
