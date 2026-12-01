package com.aleks.netfeed.crypto.secure

import java.lang.ref.WeakReference
import java.util.HashMap
import java.util.WeakHashMap

/**
 * Owns one sensitive array until it is either closed or transferred to a Candidate Cleanup Record.
 *
 * [withSecret] limits access to a callback, but Kotlin cannot prevent that callback (or code that
 * originally supplied the array) from retaining a reference. Callers must not retain the callback
 * argument, and must relinquish every other reference when ownership is transferred.
 */
class KeyHolder private constructor(
    private var resource: SecretResource?,
    private val claim: OwnershipClaim,
    private val wipeArray: (ByteArray) -> Unit
) : AutoCloseable {
    private val monitor = java.lang.Object()
    private var owner = KeyHolderOwnership.HOLDER
    private var cleanupStatus = ResourceCleanupStatus.NOT_ATTEMPTED
    private var activeUses = 0
    private val activeThreads = HashMap<Thread, Int>()
    private var activeReservation: HolderReservation? = null
    private var closingThread: Thread? = null

    val ownership: KeyHolderOwnership
        get() = synchronized(monitor) { owner }

    /** Executes [block] while this holder still owns the array. No array copy is made. */
    fun <T> withSecret(block: (ByteArray) -> T): T {
        val thread = Thread.currentThread()
        val secret = synchronized(monitor) {
            check(owner == KeyHolderOwnership.HOLDER) { "KeyHolder no longer owns this resource" }
            check(cleanupStatus == ResourceCleanupStatus.NOT_ATTEMPTED) {
                "KeyHolder cleanup outcome is unresolved"
            }
            val currentResource = checkNotNull(resource) { "KeyHolder resource was released" }
            activeUses++
            activeThreads[thread] = (activeThreads[thread] ?: 0) + 1
            currentResource
        }

        try {
            return secret.withBytes(block)
        } finally {
            synchronized(monitor) {
                activeUses--
                val threadUses = checkNotNull(activeThreads[thread]) - 1
                if (threadUses == 0) {
                    activeThreads.remove(thread)
                } else {
                    activeThreads[thread] = threadUses
                }
                monitor.notifyAll()
            }
        }
    }

    /** Closes access atomically, waits for current users, then wipes once. */
    override fun close() {
        val thread = Thread.currentThread()
        val secret = synchronized(monitor) {
            check(!activeThreads.containsKey(thread)) {
                "A holder cannot be closed from inside its own access callback"
            }

            var waitedForAnotherClose = false
            var acquired: SecretResource? = null
            while (acquired == null) {
                when (owner) {
                    KeyHolderOwnership.RELEASED -> return
                    KeyHolderOwnership.CCR -> throw IllegalStateException("Resource is owned by its CCR")
                    KeyHolderOwnership.TRANSFERRING -> awaitStateChangeLocked()
                    KeyHolderOwnership.RELEASING -> {
                        if (closingThread === thread) {
                            throw IllegalStateException("Reentrant close is not allowed")
                        }
                        waitedForAnotherClose = true
                        awaitStateChangeLocked()
                    }
                    KeyHolderOwnership.HOLDER -> {
                        check(cleanupStatus == ResourceCleanupStatus.NOT_ATTEMPTED) {
                            "KeyHolder cleanup outcome is unresolved"
                        }
                        if (waitedForAnotherClose) {
                            throw IllegalStateException("The concurrent close attempt did not complete")
                        }
                        owner = KeyHolderOwnership.RELEASING
                        closingThread = thread
                        try {
                            while (activeUses > 0) {
                                monitor.wait()
                            }
                        } catch (interrupted: InterruptedException) {
                            owner = KeyHolderOwnership.HOLDER
                            closingThread = null
                            monitor.notifyAll()
                            Thread.currentThread().interrupt()
                            throw IllegalStateException(
                                "Interrupted while waiting for active holder access",
                                interrupted
                            )
                        }
                        acquired = checkNotNull(resource) { "KeyHolder resource was released" }
                    }
                }
            }
            checkNotNull(acquired)
        }

        var completed = false
        var attemptStatus = ResourceCleanupStatus.UNKNOWN
        try {
            attemptStatus = secret.wipeAndVerify(wipeArray)
            check(attemptStatus == ResourceCleanupStatus.CONFIRMED_CLEAN) {
                "KeyHolder resource was not fully cleared"
            }
            completed = true
        } finally {
            synchronized(monitor) {
                owner = if (completed) KeyHolderOwnership.RELEASED else KeyHolderOwnership.HOLDER
                if (completed) {
                    resource = null
                    cleanupStatus = ResourceCleanupStatus.CONFIRMED_CLEAN
                } else {
                    cleanupStatus = attemptStatus
                }
                closingThread = null
                monitor.notifyAll()
            }
        }
    }

    /** Starts a transfer without exposing the array or waiting for active callbacks. */
    internal fun reserveForCcr(): HolderReservationResult = synchronized(monitor) {
        if (owner != KeyHolderOwnership.HOLDER || resource == null) {
            return@synchronized HolderReservationResult.Rejected(RegistrationRejection.NOT_OWNED)
        }
        if (activeThreads.containsKey(Thread.currentThread())) {
            return@synchronized HolderReservationResult.Rejected(RegistrationRejection.ACTIVE_ACCESS)
        }

        val reservation = HolderReservation(this, checkNotNull(resource), claim, cleanupStatus)
        val result = HolderReservationResult.Reserved(reservation)
        owner = KeyHolderOwnership.TRANSFERRING
        activeReservation = reservation
        result
    }

    internal fun transferReserved(reservation: HolderReservation): HolderTransferResult = synchronized(monitor) {
        if (owner != KeyHolderOwnership.TRANSFERRING || activeReservation !== reservation) {
            return@synchronized HolderTransferResult.Rejected(RegistrationRejection.NOT_OWNED)
        }
        if (activeThreads.containsKey(Thread.currentThread())) {
            releaseReservationLocked(reservation)
            return@synchronized HolderTransferResult.Rejected(RegistrationRejection.ACTIVE_ACCESS)
        }

        try {
            while (activeUses > 0) {
                monitor.wait()
            }
        } catch (interrupted: InterruptedException) {
            releaseReservationLocked(reservation)
            Thread.currentThread().interrupt()
            return@synchronized HolderTransferResult.Rejected(RegistrationRejection.INTERRUPTED)
        }

        val ownedResource = resource
            ?: return@synchronized HolderTransferResult.Rejected(RegistrationRejection.NOT_OWNED)
        val result = HolderTransferResult.Accepted(
            ownedResource,
            claim,
            reservation.cleanupStatus
        )
        resource = null
        owner = KeyHolderOwnership.CCR
        activeReservation = null
        cleanupStatus = ResourceCleanupStatus.NOT_ATTEMPTED
        monitor.notifyAll()
        result
    }

    internal fun releaseReservation(reservation: HolderReservation): Boolean = synchronized(monitor) {
        releaseReservationLocked(reservation)
    }

    private fun releaseReservationLocked(reservation: HolderReservation): Boolean {
        if (owner != KeyHolderOwnership.TRANSFERRING || activeReservation !== reservation) return false
        owner = KeyHolderOwnership.HOLDER
        activeReservation = null
        monitor.notifyAll()
        return true
    }

    @Throws(InterruptedException::class)
    private fun awaitStateChangeLocked() {
        try {
            monitor.wait()
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IllegalStateException("Interrupted while waiting for ownership transition", interrupted)
        }
    }

    companion object {
        /** Adopts [bytes] without copying it. The caller must relinquish all other references. */
        fun adopt(bytes: ByteArray): KeyHolder = adoptInternal(bytes) { it.fill(0) }

        internal fun adopt(bytes: ByteArray, wipeArray: (ByteArray) -> Unit): KeyHolder =
            adoptInternal(bytes, wipeArray)

        private fun adoptInternal(bytes: ByteArray, wipeArray: (ByteArray) -> Unit): KeyHolder {
            val claim = OwnershipClaims.claim(bytes)
            return KeyHolder(SecretResource(bytes), claim, wipeArray)
        }
    }
}

/** No mutable-array accessor is exposed; access and wiping remain controlled operations. */
internal class SecretResource(private val bytes: ByteArray) {
    fun <T> withBytes(block: (ByteArray) -> T): T = block(bytes)

    fun wipeAndVerify(wipeArray: (ByteArray) -> Unit): ResourceCleanupStatus {
        wipeArray(bytes)
        return if (bytes.all { it == 0.toByte() }) {
            ResourceCleanupStatus.CONFIRMED_CLEAN
        } else {
            ResourceCleanupStatus.CONFIRMED_NOT_CLEAN
        }
    }
}

enum class KeyHolderOwnership {
    HOLDER,
    TRANSFERRING,
    CCR,
    RELEASING,
    RELEASED
}

internal class OwnershipClaim

internal sealed interface HolderReservationResult {
    class Reserved(val reservation: HolderReservation) : HolderReservationResult
    data class Rejected(val reason: RegistrationRejection) : HolderReservationResult
}

internal class HolderReservation internal constructor(
    private val holder: KeyHolder,
    val resource: SecretResource,
    val claim: OwnershipClaim,
    val cleanupStatus: ResourceCleanupStatus
) {
    fun transferToCcr(): HolderTransferResult = holder.transferReserved(this)
    fun release(): Boolean = holder.releaseReservation(this)
}

internal sealed interface HolderTransferResult {
    class Accepted(
        val resource: SecretResource,
        val claim: OwnershipClaim,
        val cleanupStatus: ResourceCleanupStatus
    ) : HolderTransferResult
    data class Rejected(val reason: RegistrationRejection) : HolderTransferResult
}

/** Prevents two live holders/records from adopting the same array instance. */
private object OwnershipClaims {
    private val claims = WeakHashMap<ByteArray, WeakReference<OwnershipClaim>>()

    fun claim(bytes: ByteArray): OwnershipClaim = synchronized(claims) {
        check(claims[bytes]?.get() == null) { "This ByteArray instance already has an owner" }
        OwnershipClaim().also { claims[bytes] = WeakReference(it) }
    }
}
