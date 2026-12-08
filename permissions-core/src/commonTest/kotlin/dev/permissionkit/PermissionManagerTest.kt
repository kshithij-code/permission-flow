package dev.permissionkit

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
private class Harness(val scheduler: TestCoroutineScheduler, scope: CoroutineScope) {
    val delegate = FakeDelegate()
    val lifecycle = FakeLifecycle()
    val services = FakeServices()
    val manager = createPermissionManager(
        PlatformComponents(delegate, lifecycle, services) {}, PermissionManagerConfig(), StandardTestDispatcher(scheduler),
    ) { 0L }
    val events = mutableListOf<PermissionEvent>()
    init {
        scope.launch(UnconfinedTestDispatcher(scheduler)) { manager.events.collect { events += it } }
        scheduler.advanceUntilIdle() // let the manager subscribe to lifecycle/native flows
    }
    inline fun <reified T : PermissionEvent> of() = events.filterIsInstance<T>()
    fun transitions() = events.filterIsInstance<PermissionTransitionEvent>()
}

private val Cam = Permission.Camera
private val Mic = Permission.Microphone

@OptIn(ExperimentalCoroutinesApi::class)
class PermissionManagerTest {

    @Test fun initialSnapshotIsNotATransition() = runTest {
        val h = Harness(testScheduler, backgroundScope)
        h.delegate.statuses[Cam] = PermissionResult.Granted
        h.manager.register(setOf(Cam, Mic)).join()
        assertEquals(PermissionResult.Granted, h.manager.states.value[Cam])
        assertEquals(PermissionResult.NotDetermined, h.manager.states.value[Mic])
        assertEquals(1, h.of<InitialSnapshot>().size)
        assertTrue(h.transitions().isEmpty())
    }

    @Test fun foregroundReconciliationEmitsRevokedThenRestored() = runTest {
        val h = Harness(testScheduler, backgroundScope)
        h.delegate.statuses[Cam] = PermissionResult.Granted
        h.manager.register(setOf(Cam)).join()

        h.delegate.statuses[Cam] = PermissionResult.Denied
        h.lifecycle.flow.emit(AppLifecycleEvent.Foreground); advanceUntilIdle()
        val revoked = h.of<PermissionRevoked>().single()
        assertEquals(ChangeCause.AppForeground, revoked.cause)
        assertEquals(PermissionResult.Denied, h.manager.states.value[Cam])
        assertEquals(1, h.of<AppReturnedToForeground>().size)

        h.delegate.statuses[Cam] = PermissionResult.Granted
        h.lifecycle.flow.emit(AppLifecycleEvent.Foreground); advanceUntilIdle()
        assertEquals(1, h.of<PermissionRestored>().size)
    }

    @Test fun noDuplicateEventsWhenNothingChanged() = runTest {
        val h = Harness(testScheduler, backgroundScope)
        h.manager.register(setOf(Cam)).join()
        repeat(3) { h.lifecycle.flow.emit(AppLifecycleEvent.Foreground); advanceUntilIdle() }
        assertTrue(h.transitions().isEmpty())
        assertEquals(3, h.of<AppReturnedToForeground>().size)
    }

    @Test fun nativeCallbackReconcilesOnlyThatPermission() = runTest {
        val h = Harness(testScheduler, backgroundScope)
        h.delegate.statuses[Cam] = PermissionResult.Granted
        h.manager.register(setOf(Cam)).join()
        h.delegate.statuses[Cam] = PermissionResult.Denied
        h.delegate.native.emit(setOf(Cam)); advanceUntilIdle()
        assertEquals(ChangeCause.NativeCallback, h.of<PermissionRevoked>().single().cause)
    }

    @Test fun multipleSubscribersReceiveSameEvents() = runTest {
        val h = Harness(testScheduler, backgroundScope)
        val second = mutableListOf<PermissionEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { h.manager.events.collect { second += it } }
        h.manager.register(setOf(Cam)).join()
        h.manager.request(Cam)
        assertEquals(h.events, second)
        assertTrue(second.isNotEmpty())
    }

    @Test fun lateSubscriberMissesEventsButStateIsCurrent() = runTest {
        val h = Harness(testScheduler, backgroundScope)
        h.manager.request(Cam)
        val late = mutableListOf<PermissionEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { h.manager.events.collect { late += it } }
        advanceUntilIdle()
        assertTrue(late.isEmpty()) // replay = 0
        assertEquals(PermissionResult.Granted, h.manager.states.value[Cam])
    }

    @Test fun requestUpdatesRegistryAndEmitsGrantedWithRequestId() = runTest {
        val h = Harness(testScheduler, backgroundScope)
        val r = h.manager.request(Cam)
        assertEquals(PermissionResult.Granted, r.state)
        assertEquals(RequestOutcome.Completed, r.outcome)
        val granted = h.of<PermissionGranted>().single()
        assertEquals(ChangeCause.Request, granted.cause)
        assertEquals(r.requestId, granted.requestId)
        assertEquals(1, h.of<PermissionRequestStarted>().size)
        assertEquals(1, h.of<PermissionRequestCompleted>().size)
    }

    @Test fun partialGrantIsReported() = runTest {
        val h = Harness(testScheduler, backgroundScope)
        h.delegate.userAnswers[Mic] = PermissionResult.Denied
        val r = h.manager.request(setOf(Cam, Mic))
        assertEquals(setOf(Cam), r.granted)
        assertEquals(setOf(Mic), r.notGranted)
        assertTrue(r.partiallyGranted)
        assertEquals(1, h.of<PermissionGranted>().size)
        assertEquals(1, h.of<PermissionDenied>().size)
        assertEquals(PermissionResult.Denied, h.of<PermissionRequestCompleted>().single().results[Mic])
    }

    @Test fun deniedRequestCompletionReportsDeniedStateWithoutRepeatingTransition() = runTest {
        val h = Harness(testScheduler, backgroundScope)
        h.delegate.userAnswers[Cam] = PermissionResult.PermanentlyDenied

        h.manager.request(Cam)
        h.manager.request(Cam)

        assertEquals(2, h.of<PermissionRequestCompleted>().size)
        assertTrue(h.of<PermissionRequestCompleted>().all {
            it.results[Cam] == PermissionResult.PermanentlyDenied
        })
        assertEquals(1, h.of<PermissionPermanentlyDenied>().size)
    }

    @Test fun onlyMissingSkipsGranted() = runTest {
        val h = Harness(testScheduler, backgroundScope)
        h.delegate.statuses[Cam] = PermissionResult.Granted
        val r = h.manager.request(setOf(Cam, Mic))
        assertEquals(listOf(setOf<Permission>(Mic)), h.delegate.requestLog)
        assertEquals(RequestOutcome.AlreadyGranted, r.results.getValue(Cam).outcome)
    }

    @Test fun backgroundLocationIsStagedAfterForeground() = runTest {
        val h = Harness(testScheduler, backgroundScope)
        val r = h.manager.request(Permission.BackgroundLocation)
        assertEquals(listOf(setOf(Permission.FineLocation), setOf(Permission.BackgroundLocation)), h.delegate.requestLog)
        assertTrue(r.isGranted)
    }

    @Test fun deniedPrerequisiteBlocksDependent() = runTest {
        val h = Harness(testScheduler, backgroundScope)
        h.delegate.userAnswers[Permission.FineLocation] = PermissionResult.Denied
        val r = h.manager.request(Permission.BackgroundLocation)
        assertEquals(RequestOutcome.DependencyNotSatisfied, r.outcome)
        assertEquals(listOf(setOf<Permission>(Permission.FineLocation)), h.delegate.requestLog)
    }

    @Test fun duplicateSimultaneousRequestsShareOneNativeRequest() = runTest {
        val h = Harness(testScheduler, backgroundScope)
        h.delegate.gate = CompletableDeferred()
        val a = async { h.manager.request(Cam) }
        val b = async { h.manager.request(Cam) }
        advanceUntilIdle()
        h.delegate.gate!!.complete(Unit)
        assertEquals(PermissionResult.Granted, a.await().state)
        assertEquals(PermissionResult.Granted, b.await().state)
        assertEquals(1, h.delegate.requestLog.size)
    }

    @Test fun concurrentDifferentRequestsAreSerialized() = runTest {
        val h = Harness(testScheduler, backgroundScope)
        h.delegate.gate = CompletableDeferred()
        val a = async { h.manager.request(Cam) }
        val b = async { h.manager.request(Mic) }
        advanceUntilIdle()
        assertEquals(listOf(setOf<Permission>(Cam)), h.delegate.requestLog) // Mic waits in the queue
        h.delegate.gate!!.complete(Unit)
        a.await(); b.await()
        assertEquals(1, h.delegate.maxActive)
        assertEquals(listOf(setOf(Cam), setOf(Mic)), h.delegate.requestLog)
    }

    @Test fun cancellingAQueuedRequestSkipsItNatively() = runTest {
        val h = Harness(testScheduler, backgroundScope)
        h.delegate.gate = CompletableDeferred()
        val a = async { h.manager.request(Cam) }
        val b = async { h.manager.request(Mic) }
        advanceUntilIdle()
        b.cancelAndJoin(); advanceUntilIdle()
        h.delegate.gate!!.complete(Unit)
        a.await(); advanceUntilIdle()
        assertEquals(listOf(setOf<Permission>(Cam)), h.delegate.requestLog)
        val cancelled = h.of<PermissionRequestCancelled>().single()
        assertEquals(setOf(Mic), cancelled.permissions)
        assertEquals(false, cancelled.whileInFlight)
    }

    @Test fun cancellingInFlightStillReconcilesState() = runTest {
        val h = Harness(testScheduler, backgroundScope)
        h.delegate.gate = CompletableDeferred()
        val a = async { h.manager.request(Cam) }
        advanceUntilIdle()
        a.cancelAndJoin()
        assertEquals(true, h.of<PermissionRequestCancelled>().single().whileInFlight)
        h.delegate.gate!!.complete(Unit); advanceUntilIdle()
        assertEquals(PermissionResult.Granted, h.manager.states.value[Cam])
        assertTrue(h.of<PermissionRequestCompleted>().isEmpty())
    }

    @Test fun unsupportedPermissionIsNeverRequestedNatively() = runTest {
        val h = Harness(testScheduler, backgroundScope)
        h.delegate.unsupported += Mic
        val r = h.manager.request(Mic)
        assertEquals(RequestOutcome.Unsupported, r.outcome)
        assertTrue(h.delegate.requestLog.isEmpty())
    }

    @Test fun missingConfigurationFailsRequestAndEmitsConfigError() = runTest {
        val h = Harness(testScheduler, backgroundScope)
        h.delegate.configErrors[Cam] = PermissionError(PermissionErrorKind.MissingInfoPlistKey, "NSCameraUsageDescription")
        val r = h.manager.request(Cam)
        assertEquals(RequestOutcome.Failed, r.outcome)
        assertEquals(PermissionErrorKind.MissingInfoPlistKey, r.error?.kind)
        assertTrue(h.delegate.requestLog.isEmpty())
        assertTrue(h.of<PermissionConfigurationError>().isNotEmpty())
    }

    @Test fun platformFailureIsReportedAndManagerRecovers() = runTest {
        val h = Harness(testScheduler, backgroundScope)
        h.delegate.failWith = IllegalStateException("boom")
        val r = h.manager.request(Cam)
        assertEquals(RequestOutcome.Failed, r.outcome)
        assertEquals(1, h.of<PermissionRequestFailed>().size)
        h.delegate.failWith = null
        assertEquals(PermissionResult.Granted, h.manager.request(Cam).state)
    }

    @Test fun groupEventsFollowMemberStates() = runTest {
        val h = Harness(testScheduler, backgroundScope)
        val group = PermissionGroup("driver", required = setOf(Permission.FineLocation), optional = setOf(Cam))
        h.manager.register(group).join()
        assertEquals(GroupStatus.Undetermined, h.manager.groupStates.value.getValue("driver").status)
        assertTrue(h.of<GroupPartiallyGranted>().isEmpty()) // registration is a snapshot, not a transition

        h.manager.request(Permission.FineLocation)
        val partial = h.of<GroupPartiallyGranted>().single()
        assertTrue(partial.current.requiredSatisfied)

        h.manager.request(Cam)
        assertEquals(1, h.of<GroupFullyGranted>().size)

        h.delegate.statuses[Cam] = PermissionResult.Denied
        h.delegate.statuses[Permission.FineLocation] = PermissionResult.Denied
        h.manager.reconcileNow()
        assertEquals(1, h.of<GroupDenied>().size)
    }

    @Test fun serviceChangesEmitEventsButUnknownResolvesSilently() = runTest {
        val h = Harness(testScheduler, backgroundScope)
        h.services.current[DeviceService.Location] = ServiceState.Enabled
        h.manager.monitorServices(setOf(DeviceService.Location)).join(); advanceUntilIdle()
        h.services.set(DeviceService.Location, ServiceState.Disabled); advanceUntilIdle()
        assertEquals(1, h.of<DeviceServiceDisabled>().size)
        assertEquals(ServiceState.Disabled, h.manager.serviceStates.value[DeviceService.Location])
        h.services.set(DeviceService.Location, ServiceState.Unknown); advanceUntilIdle()
        h.services.set(DeviceService.Location, ServiceState.Enabled); advanceUntilIdle()
        assertTrue(h.of<DeviceServiceEnabled>().isEmpty())
        h.manager.close()
    }

    @Test fun openSettingsForwardsTargetAndComingBackReconciles() = runTest {
        val h = Harness(testScheduler, backgroundScope)
        h.delegate.statuses[Cam] = PermissionResult.PermanentlyDenied
        h.manager.register(setOf(Cam)).join()
        assertTrue(h.manager.openSettings(SettingsTarget.ForPermission(Cam)))
        assertEquals(listOf<SettingsTarget>(SettingsTarget.ForPermission(Cam)), h.delegate.openedSettings)
        // user flips the toggle in Settings, then returns to the app
        h.delegate.statuses[Cam] = PermissionResult.Granted
        h.lifecycle.flow.emit(AppLifecycleEvent.Foreground); advanceUntilIdle()
        val g = h.of<PermissionGranted>().single()
        assertEquals(ChangeCause.AppForeground, g.cause)
    }

    @Test fun unregisterKeepsGroupMembers() = runTest {
        val h = Harness(testScheduler, backgroundScope)
        h.manager.register(PermissionGroup("g", required = setOf(Cam))).join()
        h.manager.register(setOf(Mic)).join()
        h.manager.unregister(setOf(Cam, Mic)).join()
        assertTrue(Cam in h.manager.states.value)
        assertTrue(Mic !in h.manager.states.value)
    }
}
