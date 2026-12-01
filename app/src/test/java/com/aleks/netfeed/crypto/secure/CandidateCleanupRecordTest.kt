package com.aleks.netfeed.crypto.secure

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.assertSame
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.IdentityHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class CandidateCleanupRecordTest {

    @Test
    fun registerTransfersOwnershipToRecord() {
        val holder = KeyHolder.adopt(ByteArray(32) { 7 })
        val record = CandidateCleanupRecord()

        val result = record.register(holder)

        assertTrue(result is RegistrationResult.Accepted)
        assertEquals(KeyHolderOwnership.CCR, holder.ownership)
        assertThrows(IllegalStateException::class.java) { holder.withSecret { it.size } }
        val snapshot = record.resourceSnapshots().single()
        assertEquals(RegistrationStatus.ACCEPTED, snapshot.registrationStatus)
        assertFalse(snapshot.reservationActive)
    }

    @Test
    fun repeatedRegistrationOfSameArrayIsRejected() {
        val bytes = ByteArray(32) { 9 }
        val holder = KeyHolder.adopt(bytes)
        val record = CandidateCleanupRecord()

        assertTrue(record.register(holder) is RegistrationResult.Accepted)
        val repeated = record.register(holder)

        assertEquals(
            RegistrationRejection.NOT_OWNED,
            (repeated as RegistrationResult.Rejected).reason
        )
        assertThrows(IllegalStateException::class.java) { KeyHolder.adopt(bytes) }
        assertEquals(2, record.resourceSnapshots().size)
        assertEquals(RegistrationStatus.ACCEPTED, record.resourceSnapshots()[0].registrationStatus)
        assertEquals(RegistrationStatus.REJECTED, record.resourceSnapshots()[1].registrationStatus)
    }

    @Test
    fun differentArraysReceiveDifferentResourceIdsAndVersions() {
        val record = CandidateCleanupRecord()
        val first = record.register(KeyHolder.adopt(ByteArray(32) { 1 })) as RegistrationResult.Accepted
        val second = record.register(KeyHolder.adopt(ByteArray(32) { 2 })) as RegistrationResult.Accepted

        assertNotEquals(first.resourceId, second.resourceId)
        assertNotEquals(first.resourceVersion, second.resourceVersion)
        assertEquals(2, record.resourceSnapshots().size)
    }

    @Test
    fun registrationAfterSealIsRejectedAndHolderKeepsOwnership() {
        val record = CandidateCleanupRecord()
        assertTrue(record.seal(noResourcesCreated = true))

        val holder = KeyHolder.adopt(byteArrayOf(4, 5, 6))
        val result = record.register(holder)

        assertEquals(RegistrationRejection.SEALED, (result as RegistrationResult.Rejected).reason)
        assertEquals(KeyHolderOwnership.HOLDER, holder.ownership)
        assertEquals(3, holder.withSecret { it.size })
        assertEquals(RegistrationStatus.REJECTED, record.resourceSnapshots().single().registrationStatus)
        assertFalse(record.resourceSnapshots().single().reservationActive)
        holder.close()
    }

    @Test
    fun cleanupWipesTheExactRegisteredArrayInstance() {
        val original = ByteArray(32) { 0x5a }
        val holder = KeyHolder.adopt(original)
        val record = CandidateCleanupRecord()
        assertTrue(record.register(holder) is RegistrationResult.Accepted)
        assertTrue(record.seal())

        assertEquals(CleanupOutcome.WIPED, record.cleanup())
        assertTrue(original.all { it == 0.toByte() })
    }

    @Test
    fun releasedHolderDoesNotProvideFurtherAccess() {
        val bytes = ByteArray(16) { 3 }
        val holder = KeyHolder.adopt(bytes)

        holder.close()

        assertEquals(KeyHolderOwnership.RELEASED, holder.ownership)
        assertTrue(bytes.all { it == 0.toByte() })
        assertThrows(IllegalStateException::class.java) { holder.withSecret { it.size } }
    }

    @Test
    fun cleanupWipesEveryRegisteredResource() {
        val first = ByteArray(32) { 1 }
        val second = ByteArray(32) { 2 }
        val record = CandidateCleanupRecord()
        assertTrue(record.register(KeyHolder.adopt(first)) is RegistrationResult.Accepted)
        assertTrue(record.register(KeyHolder.adopt(second)) is RegistrationResult.Accepted)
        assertTrue(record.seal())

        assertEquals(CleanupOutcome.WIPED, record.cleanup())
        assertTrue(first.all { it == 0.toByte() })
        assertTrue(second.all { it == 0.toByte() })
        assertTrue(record.resourceSnapshots().all {
            it.cleanupStatus == ResourceCleanupStatus.CONFIRMED_CLEAN
        })
    }

    @Test
    fun sealedEmptySetIsCleanupNotRequiredRatherThanWiped() {
        val record = CandidateCleanupRecord()

        assertFalse(record.seal())
        assertEquals(CleanupOutcome.NOT_READY, record.cleanup())
        assertTrue(record.seal(noResourcesCreated = true))
        assertEquals(CleanupOutcome.CLEANUP_NOT_REQUIRED, record.cleanup())
        assertNotEquals(CleanupOutcome.WIPED, record.cleanupOutcome)
    }

    @Test
    fun cleanupExceptionDoesNotProduceWipedOrEraseOtherResults() {
        val failedBytes = ByteArray(16) { 8 }
        val cleanBytes = ByteArray(16) { 6 }
        val record = CandidateCleanupRecord { bytes ->
            if (bytes === failedBytes) {
                bytes[0] = 0
                throw IllegalStateException("injected wipe failure")
            }
            bytes.fill(0)
        }
        assertTrue(record.register(KeyHolder.adopt(failedBytes)) is RegistrationResult.Accepted)
        assertTrue(record.register(KeyHolder.adopt(cleanBytes)) is RegistrationResult.Accepted)
        assertTrue(record.seal())

        assertEquals(CleanupOutcome.WIPE_FAILED, record.cleanup())
        val states = record.resourceSnapshots().map { it.cleanupStatus }
        assertEquals(ResourceCleanupStatus.UNKNOWN, states[0])
        assertEquals(ResourceCleanupStatus.CONFIRMED_CLEAN, states[1])
        assertTrue(cleanBytes.all { it == 0.toByte() })
        assertNotEquals(CleanupOutcome.WIPED, record.cleanupOutcome)
    }

    @Test
    fun failedHolderCleanupIsQuarantinedAndTransferredWithoutRetry() {
        val failedBytes = ByteArray(16) { 8 }
        val eligibleBytes = ByteArray(16) { 6 }
        val holderWipes = java.util.concurrent.atomic.AtomicInteger()
        val ccrFailedWipes = java.util.concurrent.atomic.AtomicInteger()
        val ccrEligibleWipes = java.util.concurrent.atomic.AtomicInteger()
        val holder = KeyHolder.adopt(failedBytes) { bytes ->
            holderWipes.incrementAndGet()
            bytes[0] = 0
            throw IllegalStateException("injected partial wipe failure")
        }
        val originalResource = holderResource(holder)

        assertThrows(IllegalStateException::class.java) { holder.close() }
        assertThrows(IllegalStateException::class.java) { holder.withSecret { it.size } }
        assertThrows(IllegalStateException::class.java) { holder.close() }
        assertEquals(1, holderWipes.get())

        val record = CandidateCleanupRecord(wipeArray = { bytes ->
            if (bytes === failedBytes) {
                ccrFailedWipes.incrementAndGet()
                bytes.fill(0)
            } else {
                ccrEligibleWipes.incrementAndGet()
                bytes.fill(0)
            }
        })
        assertTrue(record.register(holder) is RegistrationResult.Accepted)
        assertEquals(KeyHolderOwnership.CCR, holder.ownership)
        assertEquals(ResourceCleanupStatus.UNKNOWN, record.resourceSnapshots()[0].cleanupStatus)
        val transferredResource = checkNotNull(ccrResource(record, 0))
        assertSame(originalResource, transferredResource)
        assertSame(failedBytes, secretBytes(transferredResource))

        assertTrue(record.register(KeyHolder.adopt(eligibleBytes)) is RegistrationResult.Accepted)
        assertTrue(record.seal())
        assertEquals(CleanupOutcome.WIPE_FAILED, record.cleanup())
        assertEquals(0, ccrFailedWipes.get())
        assertEquals(1, ccrEligibleWipes.get())
        assertTrue(eligibleBytes.all { it == 0.toByte() })

        val snapshotsAfterCleanup = record.resourceSnapshots()
        assertEquals(ResourceCleanupStatus.UNKNOWN, snapshotsAfterCleanup[0].cleanupStatus)
        assertEquals(ResourceCleanupStatus.CONFIRMED_CLEAN, snapshotsAfterCleanup[1].cleanupStatus)
        assertEquals(CleanupOutcome.WIPE_FAILED, record.cleanup())
        assertEquals(0, ccrFailedWipes.get())
        assertEquals(1, ccrEligibleWipes.get())
        assertSame(transferredResource, ccrResource(record, 0))
        assertEquals(ResourceCleanupStatus.UNKNOWN, record.resourceSnapshots()[0].cleanupStatus)
    }

    @Test
    fun confirmedNotCleanHolderStatusTransfersWithoutRetry() {
        val bytes = ByteArray(16) { 5 }
        val holderWipes = java.util.concurrent.atomic.AtomicInteger()
        val ccrWipes = java.util.concurrent.atomic.AtomicInteger()
        val holder = KeyHolder.adopt(bytes) { holderWipes.incrementAndGet() }

        assertThrows(IllegalStateException::class.java) { holder.close() }
        assertEquals(1, holderWipes.get())
        assertThrows(IllegalStateException::class.java) { holder.withSecret { it.size } }
        assertThrows(IllegalStateException::class.java) { holder.close() }
        assertEquals(1, holderWipes.get())

        val record = CandidateCleanupRecord(wipeArray = {
            ccrWipes.incrementAndGet()
            it.fill(0)
        })
        assertTrue(record.register(holder) is RegistrationResult.Accepted)
        assertEquals(
            ResourceCleanupStatus.CONFIRMED_NOT_CLEAN,
            record.resourceSnapshots().single().cleanupStatus
        )
        assertTrue(record.seal())
        assertEquals(CleanupOutcome.WIPE_FAILED, record.cleanup())
        assertEquals(0, ccrWipes.get())
        assertEquals(ResourceCleanupStatus.CONFIRMED_NOT_CLEAN, record.resourceSnapshots().single().cleanupStatus)
        assertTrue(bytes.any { it != 0.toByte() })
    }

    @Test
    fun interruptedRegistrationAfterFailedCleanupPreservesHolderStatus() {
        val bytes = ByteArray(8) { 7 }
        val holderWipes = java.util.concurrent.atomic.AtomicInteger()
        val holder = KeyHolder.adopt(bytes) {
            holderWipes.incrementAndGet()
            throw IllegalStateException("injected wipe failure")
        }
        assertThrows(IllegalStateException::class.java) { holder.close() }

        val hookEntered = CountDownLatch(1)
        val releaseHook = CountDownLatch(1)
        val blockedRecord = CandidateCleanupRecord(afterReservationCreated = {
            hookEntered.countDown()
            check(releaseHook.await(5, TimeUnit.SECONDS))
        })
        val failure = AtomicReference<Throwable?>(null)
        val registration = Thread {
            try {
                blockedRecord.register(holder)
            } catch (caught: Throwable) {
                failure.set(caught)
            }
        }
        try {
            registration.start()
            assertTrue(hookEntered.await(5, TimeUnit.SECONDS))
            registration.interrupt()
            join(registration)
        } finally {
            releaseHook.countDown()
            if (registration.isAlive) registration.interrupt()
            registration.join(5_000)
        }

        assertTrue(failure.get() is InterruptedException)
        assertEquals(KeyHolderOwnership.HOLDER, holder.ownership)
        assertEquals(1, holderWipes.get())
        assertEquals(RegistrationStatus.REJECTED, blockedRecord.resourceSnapshots().single().registrationStatus)
        assertThrows(IllegalStateException::class.java) { holder.withSecret { it.size } }
        assertThrows(IllegalStateException::class.java) { holder.close() }
        assertEquals(1, holderWipes.get())

        val acceptedRecord = CandidateCleanupRecord()
        assertTrue(acceptedRecord.register(holder) is RegistrationResult.Accepted)
        assertEquals(ResourceCleanupStatus.UNKNOWN, acceptedRecord.resourceSnapshots().single().cleanupStatus)
        assertTrue(acceptedRecord.seal())
        assertEquals(CleanupOutcome.WIPE_FAILED, acceptedRecord.cleanup())
        assertEquals(1, holderWipes.get())
    }

    @Test
    fun concurrentCleanupCallsDoNotWipeResourceMoreThanOnce() {
        val bytes = ByteArray(16) { 7 }
        val wipeCalls = java.util.concurrent.atomic.AtomicInteger()
        val wipeStarted = CountDownLatch(1)
        val allowWipeToFinish = CountDownLatch(1)
        val record = CandidateCleanupRecord(wipeArray = { array ->
            wipeCalls.incrementAndGet()
            wipeStarted.countDown()
            check(allowWipeToFinish.await(5, TimeUnit.SECONDS)) {
                "Timed out waiting to release the cleanup callback"
            }
            array.fill(0)
        })
        assertTrue(record.register(KeyHolder.adopt(bytes)) is RegistrationResult.Accepted)
        assertTrue(record.seal())

        val firstResult = AtomicReference<CleanupOutcome?>(null)
        val firstFailure = AtomicReference<Throwable?>(null)
        val firstCleanup = Thread {
            try {
                firstResult.set(record.cleanup())
            } catch (failure: Throwable) {
                firstFailure.set(failure)
            }
        }

        try {
            firstCleanup.start()
            assertTrue(wipeStarted.await(5, TimeUnit.SECONDS))
            assertEquals(CleanupOutcome.WIPING, record.cleanup())
            assertEquals(1, wipeCalls.get())
        } finally {
            allowWipeToFinish.countDown()
            firstCleanup.join(5_000)
        }

        assertFalse("Cleanup worker did not finish", firstCleanup.isAlive)
        firstFailure.get()?.let { throw AssertionError("Cleanup worker failed", it) }
        assertEquals(CleanupOutcome.WIPED, firstResult.get())
        assertEquals(CleanupOutcome.WIPED, record.cleanupOutcome)
        assertEquals(1, wipeCalls.get())
        assertTrue(bytes.all { it == 0.toByte() })
    }

    @Test
    fun concurrentRegistrationPreventsSealingUntilTransferCompletes() {
        val record = CandidateCleanupRecord()
        val bytes = ByteArray(32) { 5 }
        val pending = startBlockedRegistration(record, KeyHolder.adopt(bytes))

        try {
            assertFalse(record.seal())
            assertEquals(1, record.pendingRegistrationCount)
        } finally {
            pending.releaseAccess.countDown()
        }

        pending.joinThreads()
        assertNotNull(pending.registration.get())
        assertTrue(pending.registration.get() is RegistrationResult.Accepted)
        assertTrue(record.seal())
        assertEquals(CleanupOutcome.WIPED, record.cleanup())
        assertTrue(bytes.all { it == 0.toByte() })
    }

    @Test
    fun unfinishedRegistrationCannotProduceWiped() {
        val record = CandidateCleanupRecord()
        val pending = startBlockedRegistration(record, KeyHolder.adopt(ByteArray(32) { 3 }))

        try {
            assertEquals(CleanupOutcome.NOT_READY, record.cleanup())
            assertNotEquals(CleanupOutcome.WIPED, record.cleanupOutcome)
        } finally {
            pending.releaseAccess.countDown()
        }

        pending.joinThreads()
        assertTrue(pending.registration.get() is RegistrationResult.Accepted)
        assertEquals(CleanupOutcome.NOT_READY, record.cleanup())
        assertTrue(record.seal())
        assertEquals(CleanupOutcome.WIPED, record.cleanup())
    }

    @Test
    fun closeBlocksNewAccessAndWaitsForCurrentAccess() {
        val bytes = ByteArray(8) { 4 }
        val wipeCalls = java.util.concurrent.atomic.AtomicInteger()
        val holder = KeyHolder.adopt(bytes) {
            wipeCalls.incrementAndGet()
            it.fill(0)
        }
        val accessEntered = CountDownLatch(1)
        val releaseAccess = CountDownLatch(1)
        val accessFailure = AtomicReference<Throwable?>(null)
        val closeFailure = AtomicReference<Throwable?>(null)
        val accessThread = Thread {
            try {
                holder.withSecret {
                    accessEntered.countDown()
                    check(releaseAccess.await(5, TimeUnit.SECONDS))
                }
            } catch (failure: Throwable) {
                accessFailure.set(failure)
            }
        }
        accessThread.start()
        assertTrue(accessEntered.await(5, TimeUnit.SECONDS))

        val closeThread = Thread {
            try {
                holder.close()
            } catch (failure: Throwable) {
                closeFailure.set(failure)
            }
        }
        closeThread.start()
        awaitOwnershipReleasing(holder)
        var callbackInvoked = false
        assertThrows(IllegalStateException::class.java) {
            holder.withSecret { callbackInvoked = true }
        }
        assertFalse(callbackInvoked)
        assertEquals(0, wipeCalls.get())

        releaseAccess.countDown()
        join(accessThread)
        join(closeThread)
        accessFailure.get()?.let { throw AssertionError("Access worker failed", it) }
        closeFailure.get()?.let { throw AssertionError("Close worker failed", it) }
        assertEquals(1, wipeCalls.get())
        assertEquals(KeyHolderOwnership.RELEASED, holder.ownership)
        assertTrue(bytes.all { it == 0.toByte() })
    }

    @Test
    fun concurrentCloseCallsWipeOnlyOnce() {
        val bytes = ByteArray(8) { 7 }
        val wipeCalls = java.util.concurrent.atomic.AtomicInteger()
        val wipeStarted = CountDownLatch(1)
        val allowWipeToFinish = CountDownLatch(1)
        val holder = KeyHolder.adopt(bytes) {
            wipeCalls.incrementAndGet()
            wipeStarted.countDown()
            check(allowWipeToFinish.await(5, TimeUnit.SECONDS))
            it.fill(0)
        }
        val firstFailure = AtomicReference<Throwable?>(null)
        val secondFailure = AtomicReference<Throwable?>(null)
        val firstClose = Thread {
            try { holder.close() } catch (failure: Throwable) { firstFailure.set(failure) }
        }
        firstClose.start()
        assertTrue(wipeStarted.await(5, TimeUnit.SECONDS))

        val secondStarted = CountDownLatch(1)
        val secondClose = Thread {
            secondStarted.countDown()
            try { holder.close() } catch (failure: Throwable) { secondFailure.set(failure) }
        }
        secondClose.start()
        assertTrue(secondStarted.await(5, TimeUnit.SECONDS))
        awaitThreadWaiting(secondClose)
        allowWipeToFinish.countDown()
        join(firstClose)
        join(secondClose)

        firstFailure.get()?.let { throw AssertionError("First close failed", it) }
        secondFailure.get()?.let { throw AssertionError("Second close failed", it) }
        assertEquals(1, wipeCalls.get())
        assertEquals(KeyHolderOwnership.RELEASED, holder.ownership)
        assertTrue(bytes.all { it == 0.toByte() })
    }

    @Test
    fun closeCannotWipeWhileRegistrationTransferIsPending() {
        val bytes = ByteArray(8) { 2 }
        val closeWipes = java.util.concurrent.atomic.AtomicInteger()
        val holder = KeyHolder.adopt(bytes) {
            closeWipes.incrementAndGet()
            it.fill(0)
        }
        val record = CandidateCleanupRecord()
        val pending = startBlockedRegistration(record, holder)
        val closeFailure = AtomicReference<Throwable?>(null)
        val closeThread = Thread {
            try { holder.close() } catch (failure: Throwable) { closeFailure.set(failure) }
        }
        closeThread.start()
        awaitThreadWaiting(closeThread)
        assertEquals(KeyHolderOwnership.TRANSFERRING, holder.ownership)

        pending.releaseAccess.countDown()
        pending.joinThreads()
        join(closeThread)
        assertTrue(pending.registration.get() is RegistrationResult.Accepted)
        assertTrue(closeFailure.get() is IllegalStateException)
        assertEquals(0, closeWipes.get())
        assertEquals(KeyHolderOwnership.CCR, holder.ownership)
        assertTrue(record.seal())
        assertEquals(CleanupOutcome.WIPED, record.cleanup())
        assertTrue(bytes.all { it == 0.toByte() })
    }

    @Test
    fun reservationVisibleBeforeHolderReservationPreventsEmptySeal() {
        val hookEntered = CountDownLatch(1)
        val releaseHook = CountDownLatch(1)
        val record = CandidateCleanupRecord(afterReservationCreated = {
            hookEntered.countDown()
            check(releaseHook.await(5, TimeUnit.SECONDS))
        })
        val bytes = ByteArray(12) { 5 }
        val holder = KeyHolder.adopt(bytes)
        val result = AtomicReference<RegistrationResult?>(null)
        val failure = AtomicReference<Throwable?>(null)
        val registration = Thread {
            try { result.set(record.register(holder)) } catch (caught: Throwable) { failure.set(caught) }
        }
        registration.start()
        assertTrue(hookEntered.await(5, TimeUnit.SECONDS))

        val snapshot = record.resourceSnapshots().single()
        assertEquals(RegistrationStatus.RESERVED, snapshot.registrationStatus)
        assertFalse(snapshot.reservationActive)
        assertNull(snapshot.version)
        assertEquals(1, record.pendingRegistrationCount)
        assertFalse(record.seal(noResourcesCreated = true))
        assertEquals(CleanupOutcome.NOT_READY, record.cleanup())

        releaseHook.countDown()
        join(registration)
        failure.get()?.let { throw AssertionError("Registration failed", it) }
        assertTrue(result.get() is RegistrationResult.Accepted)
        assertEquals(KeyHolderOwnership.CCR, holder.ownership)
        assertFalse(record.resourceSnapshots().single().reservationActive)
        assertTrue(record.seal())
        assertEquals(CleanupOutcome.WIPED, record.cleanup())
        assertTrue(bytes.all { it == 0.toByte() })
    }

    @Test
    fun competingRegistrationWaitsForOwnershipResolutionAndTracksReservation() {
        val accessEntered = CountDownLatch(1)
        val releaseAccess = CountDownLatch(1)
        val firstHookEntered = CountDownLatch(1)
        val releaseFirstHook = CountDownLatch(1)
        val secondHookEntered = CountDownLatch(1)
        val releaseSecondHook = CountDownLatch(1)
        val holder = KeyHolder.adopt(ByteArray(12) { 4 })
        val accessThread = Thread {
            holder.withSecret {
                accessEntered.countDown()
                check(releaseAccess.await(5, TimeUnit.SECONDS))
            }
        }
        var firstRegistration: Thread? = null
        var secondRegistration: Thread? = null
        accessThread.start()

        try {
            assertTrue(accessEntered.await(5, TimeUnit.SECONDS))
            val firstRecord = CandidateCleanupRecord(afterReservationCreated = {
                firstHookEntered.countDown()
                check(releaseFirstHook.await(5, TimeUnit.SECONDS))
            })
            val firstResult = AtomicReference<RegistrationResult?>(null)
            val firstFailure = AtomicReference<Throwable?>(null)
            val firstWorker = Thread {
                try {
                    firstResult.set(firstRecord.register(holder))
                } catch (failure: Throwable) {
                    firstFailure.set(failure)
                }
            }
            firstRegistration = firstWorker
            firstWorker.start()
            assertTrue(firstHookEntered.await(5, TimeUnit.SECONDS))
            assertEquals(RegistrationStatus.RESERVED, firstRecord.resourceSnapshots().single().registrationStatus)
            assertFalse(firstRecord.resourceSnapshots().single().reservationActive)
            releaseFirstHook.countDown()
            val firstPending = awaitRegistrationSnapshot(
                firstRecord,
                RegistrationStatus.TRANSFER_PENDING,
                reservationActive = true
            )
            assertEquals(KeyHolderOwnership.TRANSFERRING, holder.ownership)
            assertTrue(firstPending.reservationActive)

            val secondRecord = CandidateCleanupRecord(afterReservationCreated = {
                secondHookEntered.countDown()
                check(releaseSecondHook.await(5, TimeUnit.SECONDS))
            })
            val secondResult = AtomicReference<RegistrationResult?>(null)
            val secondFailure = AtomicReference<Throwable?>(null)
            val secondWorker = Thread {
                try {
                    secondResult.set(secondRecord.register(holder))
                } catch (failure: Throwable) {
                    secondFailure.set(failure)
                }
            }
            secondRegistration = secondWorker
            secondWorker.start()
            assertTrue(secondHookEntered.await(5, TimeUnit.SECONDS))
            assertEquals(RegistrationStatus.RESERVED, secondRecord.resourceSnapshots().single().registrationStatus)
            assertFalse(secondRecord.resourceSnapshots().single().reservationActive)

            releaseSecondHook.countDown()
            join(secondWorker)
            secondFailure.get()?.let { throw AssertionError("Second registration failed", it) }
            assertTrue(secondResult.get() is RegistrationResult.Rejected)
            assertEquals(RegistrationStatus.REJECTED, secondRecord.resourceSnapshots().single().registrationStatus)
            assertFalse(secondRecord.resourceSnapshots().single().reservationActive)
            assertFalse(secondRecord.seal(noResourcesCreated = true))
            assertEquals(KeyHolderOwnership.TRANSFERRING, holder.ownership)

            releaseAccess.countDown()
            join(accessThread)
            join(firstWorker)
            firstFailure.get()?.let { throw AssertionError("First registration failed", it) }
            assertTrue(firstResult.get() is RegistrationResult.Accepted)
            assertFalse(firstRecord.resourceSnapshots().single().reservationActive)
            assertTrue(secondRecord.seal(noResourcesCreated = true))
            assertEquals(ResourceOwnership.NOT_CCR, secondRecord.resourceSnapshots().single().ownership)
            assertEquals(CleanupOutcome.CLEANUP_NOT_REQUIRED, secondRecord.cleanup())
            assertTrue(firstRecord.seal())
            assertEquals(CleanupOutcome.WIPED, firstRecord.cleanup())
        } finally {
            releaseFirstHook.countDown()
            releaseSecondHook.countDown()
            releaseAccess.countDown()
            accessThread.join(5_000)
            firstRegistration?.join(5_000)
            secondRegistration?.join(5_000)
        }
    }

    @Test
    fun interruptedTransferClearsReservationAndKeepsHolderResourceUnresolved() {
        val accessEntered = CountDownLatch(1)
        val releaseAccess = CountDownLatch(1)
        val reservationPublished = CountDownLatch(1)
        val continueRegistration = CountDownLatch(1)
        val holder = KeyHolder.adopt(ByteArray(8) { 3 })
        val accessFailure = AtomicReference<Throwable?>(null)
        val accessThread = Thread {
            try {
                holder.withSecret {
                    accessEntered.countDown()
                    check(releaseAccess.await(5, TimeUnit.SECONDS))
                }
            } catch (failure: Throwable) {
                accessFailure.set(failure)
            }
        }
        val record = CandidateCleanupRecord(afterReservationCreated = {
            reservationPublished.countDown()
            check(continueRegistration.await(5, TimeUnit.SECONDS))
        })
        val result = AtomicReference<RegistrationResult?>(null)
        val failure = AtomicReference<Throwable?>(null)
        val registration = Thread {
            try {
                result.set(record.register(holder))
            } catch (caught: Throwable) {
                failure.set(caught)
            }
        }

        try {
            accessThread.start()
            assertTrue(accessEntered.await(5, TimeUnit.SECONDS))
            registration.start()
            assertTrue(reservationPublished.await(5, TimeUnit.SECONDS))
            continueRegistration.countDown()
            awaitThreadWaiting(registration)
            val pending = record.resourceSnapshots().single()
            assertEquals(RegistrationStatus.TRANSFER_PENDING, pending.registrationStatus)
            assertTrue(pending.reservationActive)

            registration.interrupt()
            join(registration)
            failure.get()?.let { throw AssertionError("Interrupted registration threw", it) }
            assertTrue(result.get() is RegistrationResult.Rejected)
            assertEquals(RegistrationRejection.INTERRUPTED, (result.get() as RegistrationResult.Rejected).reason)
            val rejected = record.resourceSnapshots().single()
            assertEquals(RegistrationStatus.REJECTED, rejected.registrationStatus)
            assertFalse(rejected.reservationActive)
            assertEquals(KeyHolderOwnership.HOLDER, holder.ownership)
            assertFalse(record.seal(noResourcesCreated = true))
        } finally {
            continueRegistration.countDown()
            releaseAccess.countDown()
            if (registration.isAlive) registration.interrupt()
            registration.join(5_000)
            accessThread.join(5_000)
        }

        assertFalse(registration.isAlive)
        assertFalse(accessThread.isAlive)
        accessFailure.get()?.let { throw AssertionError("Access worker failed", it) }
        if (holder.ownership == KeyHolderOwnership.HOLDER) holder.close()
        assertTrue(record.seal(noResourcesCreated = true))
    }

    @Test
    fun reservationHookExceptionLeavesInactiveRejectedSnapshot() {
        val holder = KeyHolder.adopt(ByteArray(6) { 2 })
        val record = CandidateCleanupRecord(afterReservationCreated = {
            throw IllegalStateException("injected reservation hook failure")
        })

        assertThrows(IllegalStateException::class.java) { record.register(holder) }

        val snapshot = record.resourceSnapshots().single()
        assertEquals(RegistrationStatus.REJECTED, snapshot.registrationStatus)
        assertFalse(snapshot.reservationActive)
        assertEquals(0, record.pendingRegistrationCount)
        assertEquals(KeyHolderOwnership.HOLDER, holder.ownership)
        assertFalse(record.seal(noResourcesCreated = true))
        holder.close()
        assertTrue(record.seal(noResourcesCreated = true))
    }

    @Test
    fun rejectedRegistrationDoesNotRemoveAnotherPendingClaimsEntry() {
        val accessEntered = CountDownLatch(1)
        val releaseAccess = CountDownLatch(1)
        val reservationPublished = CountDownLatch(1)
        val continueRegistration = CountDownLatch(1)
        val holder = KeyHolder.adopt(ByteArray(8) { 5 })
        val accessFailure = AtomicReference<Throwable?>(null)
        val accessThread = Thread {
            try {
                holder.withSecret {
                    accessEntered.countDown()
                    check(releaseAccess.await(5, TimeUnit.SECONDS))
                }
            } catch (failure: Throwable) {
                accessFailure.set(failure)
            }
        }
        val record = CandidateCleanupRecord(afterReservationCreated = {
            reservationPublished.countDown()
            check(continueRegistration.await(5, TimeUnit.SECONDS))
        })
        val result = AtomicReference<RegistrationResult?>(null)
        val registrationFailure = AtomicReference<Throwable?>(null)
        val registration = Thread {
            try {
                result.set(record.register(holder))
            } catch (failure: Throwable) {
                registrationFailure.set(failure)
            }
        }
        val foreignBytes = ByteArray(8) { 9 }
        val foreignRecord = CandidateCleanupRecord()
        var foreignAccepted = false

        try {
            accessThread.start()
            assertTrue(accessEntered.await(5, TimeUnit.SECONDS))
            registration.start()
            assertTrue(reservationPublished.await(5, TimeUnit.SECONDS))
            continueRegistration.countDown()
            awaitThreadWaiting(registration)
            assertEquals(1, record.pendingRegistrationCount)
            assertTrue(record.resourceSnapshots().single().reservationActive)

            val foreignResult = foreignRecord.register(KeyHolder.adopt(foreignBytes))
            foreignAccepted = foreignResult is RegistrationResult.Accepted
            assertTrue(foreignAccepted)
            val attemptsField = CandidateCleanupRecord::class.java
                .getDeclaredField("registrationAttempts")
                .apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            val foreignEntry = (attemptsField.get(foreignRecord) as List<Any>).single()
            @Suppress("UNCHECKED_CAST")
            val targetEntry = (attemptsField.get(record) as List<Any>).single()
            val claimField = targetEntry.javaClass.getDeclaredField("claim").apply { isAccessible = true }
            val claim = checkNotNull(claimField.get(targetEntry))
            val pendingClaimsField = CandidateCleanupRecord::class.java
                .getDeclaredField("pendingClaims")
                .apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            val pendingClaims = pendingClaimsField.get(record) as IdentityHashMap<Any, Any>
            pendingClaims[claim] = foreignEntry

            registration.interrupt()
            join(registration)
            registrationFailure.get()?.let { throw AssertionError("Registration threw", it) }
            assertEquals(RegistrationRejection.INTERRUPTED, (result.get() as RegistrationResult.Rejected).reason)
            assertSame(foreignEntry, pendingClaims[claim])
        } finally {
            continueRegistration.countDown()
            if (registration.isAlive) registration.interrupt()
            releaseAccess.countDown()
            registration.join(5_000)
            accessThread.join(5_000)
            when (holder.ownership) {
                KeyHolderOwnership.HOLDER -> holder.close()
                KeyHolderOwnership.CCR -> {
                    record.seal()
                    record.cleanup()
                }
                KeyHolderOwnership.TRANSFERRING,
                KeyHolderOwnership.RELEASING,
                KeyHolderOwnership.RELEASED -> Unit
            }
            if (foreignAccepted) {
                foreignRecord.seal()
                foreignRecord.cleanup()
            }
        }

        assertFalse(registration.isAlive)
        assertFalse(accessThread.isAlive)
        accessFailure.get()?.let { throw AssertionError("Access worker failed", it) }
    }

    @Test
    fun acceptedRegistrationDoesNotRemoveAnotherPendingClaimsEntry() {
        val accessEntered = CountDownLatch(1)
        val releaseAccess = CountDownLatch(1)
        val holder = KeyHolder.adopt(ByteArray(8) { 5 })
        val accessFailure = AtomicReference<Throwable?>(null)
        val accessThread = Thread {
            try {
                holder.withSecret {
                    accessEntered.countDown()
                    check(releaseAccess.await(5, TimeUnit.SECONDS))
                }
            } catch (failure: Throwable) {
                accessFailure.set(failure)
            }
        }
        val record = CandidateCleanupRecord()
        val result = AtomicReference<RegistrationResult?>(null)
        val registrationFailure = AtomicReference<Throwable?>(null)
        val registration = Thread {
            try {
                result.set(record.register(holder))
            } catch (failure: Throwable) {
                registrationFailure.set(failure)
            }
        }
        val foreignBytes = ByteArray(8) { 9 }
        val foreignRecord = CandidateCleanupRecord()
        var foreignAccepted = false

        try {
            accessThread.start()
            assertTrue(accessEntered.await(5, TimeUnit.SECONDS))
            registration.start()
            val pending = awaitRegistrationSnapshot(
                record,
                RegistrationStatus.TRANSFER_PENDING,
                reservationActive = true
            )
            assertEquals(KeyHolderOwnership.TRANSFERRING, holder.ownership)
            assertTrue(pending.reservationActive)

            val attemptsField = CandidateCleanupRecord::class.java
                .getDeclaredField("registrationAttempts")
                .apply { isAccessible = true }
            val targetEntry = (attemptsField.get(record) as List<*>).single()
            val claimField = checkNotNull(targetEntry).javaClass.getDeclaredField("claim")
                .apply { isAccessible = true }
            val claim = checkNotNull(claimField.get(targetEntry))
            val pendingClaimsField = CandidateCleanupRecord::class.java
                .getDeclaredField("pendingClaims")
                .apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            val pendingClaims = pendingClaimsField.get(record) as IdentityHashMap<Any, Any>
            assertSame(targetEntry, pendingClaims[claim])

            val foreignResult = foreignRecord.register(KeyHolder.adopt(foreignBytes))
            foreignAccepted = foreignResult is RegistrationResult.Accepted
            assertTrue(foreignAccepted)
            val foreignEntry = (attemptsField.get(foreignRecord) as List<*>).single()
            pendingClaims[claim] = checkNotNull(foreignEntry)

            releaseAccess.countDown()
            join(accessThread)
            join(registration)
            accessFailure.get()?.let { throw AssertionError("Access worker failed", it) }
            registrationFailure.get()?.let { throw AssertionError("Registration failed", it) }
            assertTrue(result.get() is RegistrationResult.Accepted)
            val accepted = record.resourceSnapshots().single()
            assertEquals(RegistrationStatus.ACCEPTED, accepted.registrationStatus)
            assertFalse(accepted.reservationActive)
            assertSame(foreignEntry, pendingClaims[claim])
        } finally {
            releaseAccess.countDown()
            accessThread.join(5_000)
            registration.join(5_000)
            when (holder.ownership) {
                KeyHolderOwnership.HOLDER -> holder.close()
                KeyHolderOwnership.CCR -> {
                    record.seal()
                    record.cleanup()
                }
                KeyHolderOwnership.TRANSFERRING,
                KeyHolderOwnership.RELEASING,
                KeyHolderOwnership.RELEASED -> Unit
            }
            if (foreignAccepted) {
                foreignRecord.seal()
                foreignRecord.cleanup()
            }
        }

        assertFalse(accessThread.isAlive)
        assertFalse(registration.isAlive)
    }

    @Test
    fun twoRecordsCannotAcceptTheSameHolderResource() {
        val bothReserved = CountDownLatch(2)
        val releaseRegistrations = CountDownLatch(1)
        val hook: () -> Unit = {
            bothReserved.countDown()
            check(releaseRegistrations.await(5, TimeUnit.SECONDS))
        }
        val firstRecord = CandidateCleanupRecord(afterReservationCreated = hook)
        val secondRecord = CandidateCleanupRecord(afterReservationCreated = hook)
        val bytes = ByteArray(10) { 6 }
        val holderWipes = java.util.concurrent.atomic.AtomicInteger()
        val holder = KeyHolder.adopt(bytes) {
            holderWipes.incrementAndGet()
            throw IllegalStateException("injected wipe failure")
        }
        assertThrows(IllegalStateException::class.java) { holder.close() }
        val firstResult = AtomicReference<RegistrationResult?>(null)
        val secondResult = AtomicReference<RegistrationResult?>(null)
        val firstFailure = AtomicReference<Throwable?>(null)
        val secondFailure = AtomicReference<Throwable?>(null)
        val firstThread = Thread {
            try { firstResult.set(firstRecord.register(holder)) } catch (failure: Throwable) { firstFailure.set(failure) }
        }
        val secondThread = Thread {
            try { secondResult.set(secondRecord.register(holder)) } catch (failure: Throwable) { secondFailure.set(failure) }
        }
        firstThread.start()
        secondThread.start()
        assertTrue(bothReserved.await(5, TimeUnit.SECONDS))
        releaseRegistrations.countDown()
        join(firstThread)
        join(secondThread)

        firstFailure.get()?.let { throw AssertionError("First registration failed", it) }
        secondFailure.get()?.let { throw AssertionError("Second registration failed", it) }
        val results = listOf(firstResult.get(), secondResult.get())
        assertEquals(1, results.count { it is RegistrationResult.Accepted })
        assertEquals(1, results.count { it is RegistrationResult.Rejected })
        assertEquals(KeyHolderOwnership.CCR, holder.ownership)
        assertEquals(1, listOf(firstRecord, secondRecord).sumOf { record ->
            record.resourceSnapshots().count { it.registrationStatus == RegistrationStatus.ACCEPTED }
        })
        val rejectedRecord = listOf(firstRecord, secondRecord).single { record ->
            record.resourceSnapshots().any { it.registrationStatus == RegistrationStatus.REJECTED }
        }
        assertTrue(rejectedRecord.seal(noResourcesCreated = true))
        assertEquals(ResourceOwnership.NOT_CCR, rejectedRecord.resourceSnapshots().single().ownership)
        val ownerRecord = listOf(firstRecord, secondRecord).single { record ->
            record.resourceSnapshots().any { it.registrationStatus == RegistrationStatus.ACCEPTED }
        }
        assertEquals(ResourceCleanupStatus.UNKNOWN, ownerRecord.resourceSnapshots().single().cleanupStatus)
        assertTrue(ownerRecord.seal())
        assertEquals(CleanupOutcome.WIPE_FAILED, ownerRecord.cleanup())
        assertEquals(ResourceCleanupStatus.UNKNOWN, ownerRecord.resourceSnapshots().single().cleanupStatus)
        assertEquals(1, holderWipes.get())
        assertTrue(bytes.any { it != 0.toByte() })
    }

    @Test
    fun failedRegistrationLeavesOwnershipWithHolder() {
        val bytes = byteArrayOf(3, 4, 5)
        val holder = KeyHolder.adopt(bytes)
        val record = CandidateCleanupRecord()
        assertTrue(record.seal(noResourcesCreated = true))

        val result = record.register(holder) as RegistrationResult.Rejected

        assertEquals(RegistrationRejection.SEALED, result.reason)
        assertEquals(KeyHolderOwnership.HOLDER, holder.ownership)
        assertSame(bytes, holder.withSecret { it })
        assertTrue(bytes.any { it != 0.toByte() })
        assertEquals(RegistrationStatus.REJECTED, record.resourceSnapshots().single().registrationStatus)
        holder.close()
    }

    private fun awaitRegistrationSnapshot(
        record: CandidateCleanupRecord,
        expectedStatus: RegistrationStatus,
        reservationActive: Boolean
    ): ResourceCleanupSnapshot {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        var lastSnapshot: ResourceCleanupSnapshot? = null
        while (System.nanoTime() < deadline) {
            lastSnapshot = record.resourceSnapshots().singleOrNull()
            if (lastSnapshot?.registrationStatus == expectedStatus &&
                lastSnapshot.reservationActive == reservationActive
            ) {
                return lastSnapshot
            }
            Thread.yield()
        }
        throw AssertionError(
            "Timed out waiting for registration snapshot " +
                "$expectedStatus with reservationActive=$reservationActive; last=$lastSnapshot"
        )
    }

    private fun holderResource(holder: KeyHolder): SecretResource {
        val field = KeyHolder::class.java.getDeclaredField("resource").apply { isAccessible = true }
        return checkNotNull(field.get(holder) as SecretResource?)
    }

    private fun ccrResource(record: CandidateCleanupRecord, index: Int): SecretResource? {
        val attemptsField = CandidateCleanupRecord::class.java
            .getDeclaredField("registrationAttempts")
            .apply { isAccessible = true }
        val entries = attemptsField.get(record) as List<*>
        val entry = checkNotNull(entries.getOrNull(index))
        val resourceField = entry.javaClass.getDeclaredField("resource").apply { isAccessible = true }
        return resourceField.get(entry) as SecretResource?
    }

    private fun secretBytes(resource: SecretResource): ByteArray {
        val field = SecretResource::class.java.getDeclaredField("bytes").apply { isAccessible = true }
        return checkNotNull(field.get(resource) as ByteArray?)
    }

    private fun awaitOwnershipReleasing(holder: KeyHolder) {
        val expected = KeyHolderOwnership.RELEASING
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (holder.ownership != expected && System.nanoTime() < deadline) Thread.yield()
        assertEquals(expected, holder.ownership)
    }

    private fun awaitThreadWaiting(thread: Thread) {
        val expected = Thread.State.WAITING
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (thread.state != expected && System.nanoTime() < deadline) Thread.yield()
        assertEquals(expected, thread.state)
    }

    private fun join(thread: Thread) {
        thread.join(5_000)
        assertFalse("Worker thread did not finish", thread.isAlive)
    }

    private fun startBlockedRegistration(
        record: CandidateCleanupRecord,
        holder: KeyHolder
    ): PendingRegistration {
        val accessStarted = CountDownLatch(1)
        val releaseAccess = CountDownLatch(1)
        val threadFailure = AtomicReference<Throwable?>(null)
        val registration = AtomicReference<RegistrationResult?>(null)

        val accessThread = Thread {
            try {
                holder.withSecret {
                    accessStarted.countDown()
                    check(releaseAccess.await(5, TimeUnit.SECONDS)) { "Timed out waiting to release test access" }
                }
            } catch (failure: Throwable) {
                threadFailure.compareAndSet(null, failure)
            }
        }
        accessThread.start()
        assertTrue(accessStarted.await(5, TimeUnit.SECONDS))

        val registrationThread = Thread {
            try {
                registration.set(record.register(holder))
            } catch (failure: Throwable) {
                threadFailure.compareAndSet(null, failure)
            }
        }
        registrationThread.start()
        awaitPendingRegistration(record)

        return PendingRegistration(
            accessThread = accessThread,
            registrationThread = registrationThread,
            releaseAccess = releaseAccess,
            registration = registration,
            threadFailure = threadFailure
        )
    }

    private fun awaitPendingRegistration(record: CandidateCleanupRecord) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (record.pendingRegistrationCount == 0 && System.nanoTime() < deadline) {
            Thread.yield()
        }
        assertEquals(1, record.pendingRegistrationCount)
    }

    private data class PendingRegistration(
        val accessThread: Thread,
        val registrationThread: Thread,
        val releaseAccess: CountDownLatch,
        val registration: AtomicReference<RegistrationResult?>,
        val threadFailure: AtomicReference<Throwable?>
    ) {
        fun joinThreads() {
            accessThread.join(5_000)
            registrationThread.join(5_000)
            assertFalse(accessThread.isAlive)
            assertFalse(registrationThread.isAlive)
            threadFailure.get()?.let { throw AssertionError("Worker thread failed", it) }
        }
    }
}

