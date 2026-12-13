package app.codingsachet.core

import kotlin.test.*

class RuntimeAccessTest {
    @Test fun defaultAccessIsAppUidAndNotChecked() {
        assertEquals(RuntimePrivilege.APP_UID, RuntimeAccess().privilege)
        assertEquals(RootStatus.NOT_CHECKED, RuntimeAccess().rootStatus)
        assertNull(RuntimeAccess().detail)
    }

    @Test fun grantedRootStatusDoesNotImplyRootPrivilegeBeforeLauncher() {
        val access = RuntimeAccess(RuntimePrivilege.APP_UID, RootStatus.GRANTED, "host uid verified")
        assertEquals(RuntimePrivilege.APP_UID, access.privilege)
        assertEquals(RootStatus.GRANTED, access.rootStatus)
    }
}
