package dev.permissionkit

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class RequestPlannerTest {
    private val deps: Map<Permission, List<Dependency>> =
        mapOf(Permission.BackgroundLocation to listOf(Dependency(Permission.FineLocation, Permission.CoarseLocation)))

    @Test fun expandAddsFirstAlternativeWhenUnsatisfied() {
        val out = RequestPlanner.expand(setOf(Permission.BackgroundLocation), emptyMap(), deps)
        assertEquals(setOf(Permission.BackgroundLocation, Permission.FineLocation), out)
    }

    @Test fun expandSkipsWhenAnyAlternativeAlreadyGranted() {
        val out = RequestPlanner.expand(setOf(Permission.BackgroundLocation), mapOf(Permission.CoarseLocation to PermissionResult.Granted), deps)
        assertEquals(setOf(Permission.BackgroundLocation), out)
    }

    @Test fun stagesOrderDependenciesFirst() {
        val s = RequestPlanner.stages(setOf(Permission.BackgroundLocation, Permission.FineLocation, Permission.Camera), deps)
        assertEquals(listOf(setOf(Permission.FineLocation, Permission.Camera), setOf(Permission.BackgroundLocation)), s)
    }

    @Test fun cyclesAreRejected() {
        val cyc = mapOf(Permission.Camera to listOf(Dependency(Permission.Microphone)), Permission.Microphone to listOf(Dependency(Permission.Camera)))
        assertFailsWith<IllegalStateException> { RequestPlanner.validate(cyc) }
    }
}
