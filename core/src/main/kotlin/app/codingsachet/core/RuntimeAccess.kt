package app.codingsachet.core

@kotlinx.serialization.Serializable
enum class RuntimePrivilege { APP_UID, ROOT }

enum class RootStatus { NOT_CHECKED, UNAVAILABLE, DENIED, TIMED_OUT, GRANTED, REVOKED, INCOMPATIBLE }

data class RuntimeAccess(
    val privilege: RuntimePrivilege = RuntimePrivilege.APP_UID,
    val rootStatus: RootStatus = RootStatus.NOT_CHECKED,
    val detail: String? = null,
)
