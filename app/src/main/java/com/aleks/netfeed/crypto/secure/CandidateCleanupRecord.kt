package com.aleks.netfeed.crypto.secure

import java.util.IdentityHashMap
import java.util.UUID

@JvmInline
value class CcrId internal constructor(val value: String)

@JvmInline
value class ResourceId internal constructor(val value: String)

/** Identifies the immutable binding of a resource entry to one ByteArray instance. */
@JvmInline
value class ResourceVersion internal constructor(val value: String)

/** A minimal record that owns registered ByteArrays and their cleanup results. */
class CandidateCleanupRecord internal constructor(
    private val afterReservationCreated: () -> Unit = {},
    private val wipeArray: (ByteArray) -> Unit = { it.fill(0) }
) {
    val id = CcrId(UUID.randomUUID().toString())

    private val lock = Any()
    private val registrationAttempts = ArrayList<RegistrationEntry>()
    private val resources = ArrayList<RegistrationEntry>()
    private val resourcesByClaim = IdentityHashMap<OwnershipClaim, RegistrationEntry>()
    private val pendingClaims = IdentityHashMap<OwnershipClaim, RegistrationEntry>()
    private var pendingRegistrations = 0
    private var state = CandidateState.BUILDING
    private var outcome = CleanupOutcome.NOT_READY

    val isSealed: Boolean
        get() = synchronized(lock) { state == CandidateState.SEALED }

    val pendingRegistrationCount: Int
        get() = synchronized(lock) { pendingRegistrations }

    val cleanupOutcome: CleanupOutcome
        get() = synchronized(lock) { outcome }

    /**
     * Publishes the CCR reservation before asking the holder for an identity token or waiting for
     * active access to finish. The token and resource wrapper never expose the underlying array.
     */
    fun register(holder: KeyHolder): RegistrationResult {
        val entry = RegistrationEntry(ResourceId(UUID.randomUUID().toString()), holder)
        synchronized(lock) {
            registrationAttempts.add(entry)
            if (state != CandidateState.BUILDING) {
                entry.status = RegistrationStatus.REJECTED
                entry.ownership = ResourceOwnership.NOT_CCR
                entry.reservationActive = false
                entry.rejectionReason = RegistrationRejection.SEALED
                entry.holder = null
                return RegistrationResult.Rejected(RegistrationRejection.SEALED, entry.id)
            }
            pendingRegistrations++
            entry.pending = true
        }

        try {
            afterReservationCreated()
        } catch (failure: Throwable) {
            reject(entry, RegistrationRejection.RESERVATION_ABORTED, holder)
            throw failure
        }

        val reservationResult = try {
            holder.reserveForCcr()
        } catch (failure: Throwable) {
            reject(entry, RegistrationRejection.RESERVATION_ABORTED, holder)
            throw failure
        }
        val reservation = when (reservationResult) {
            is HolderReservationResult.Rejected -> {
                reject(entry, reservationResult.reason, holder)
                return RegistrationResult.Rejected(reservationResult.reason, entry.id)
            }
            is HolderReservationResult.Reserved -> reservationResult.reservation
        }

        val duplicateClaim = try {
            synchronized(lock) {
                entry.reservation = reservation
                entry.reservationActive = true
                entry.status = RegistrationStatus.TRANSFER_PENDING
                entry.ownership = ResourceOwnership.KEY_HOLDER
                entry.claim = reservation.claim
                entry.resource = reservation.resource
                entry.cleanupStatus = reservation.cleanupStatus
                val duplicate = resourcesByClaim.containsKey(reservation.claim) ||
                    pendingClaims.containsKey(reservation.claim)
                if (!duplicate) {
                    entry.version = ResourceVersion(UUID.randomUUID().toString())
                    pendingClaims[reservation.claim] = entry
                    resources.add(entry)
                }
                duplicate
            }
        } catch (failure: Throwable) {
            reservation.release()
            reject(entry, RegistrationRejection.RESERVATION_ABORTED, holder)
            throw failure
        }

        if (duplicateClaim) {
            reservation.release()
            reject(entry, RegistrationRejection.DUPLICATE_RESOURCE, holder)
            return RegistrationResult.Rejected(RegistrationRejection.DUPLICATE_RESOURCE, entry.id)
        }

        val activeReservation = reservation
        val transferred = try {
            activeReservation.transferToCcr()
        } catch (failure: Throwable) {
            activeReservation.release()
            reject(entry, RegistrationRejection.RESERVATION_ABORTED, holder)
            throw failure
        }

        return when (transferred) {
            is HolderTransferResult.Rejected -> {
                activeReservation.release()
                reject(entry, transferred.reason, holder)
                RegistrationResult.Rejected(transferred.reason, entry.id)
            }
            is HolderTransferResult.Accepted -> {
                synchronized(lock) {
                    entry.reservationActive = false
                    entry.resource = transferred.resource
                    entry.claim = transferred.claim
                    entry.cleanupStatus = transferred.cleanupStatus
                    entry.reservation = null
                    entry.holder = null
                    entry.status = RegistrationStatus.ACCEPTED
                    entry.ownership = ResourceOwnership.CCR
                    entry.pending = false
                    pendingRegistrations--
                    if (pendingClaims[transferred.claim] === entry) {
                        pendingClaims.remove(transferred.claim)
                    }
                    resourcesByClaim[transferred.claim] = entry
                }
                RegistrationResult.Accepted(entry.id, checkNotNull(entry.version))
            }
        }
    }

    private fun reject(
        entry: RegistrationEntry,
        reason: RegistrationRejection,
        holder: KeyHolder
    ) {
        val holderOwnership = holder.ownership
        synchronized(lock) {
            rejectLocked(entry, reason, holderOwnership, holder)
        }
    }

    private fun rejectLocked(
        entry: RegistrationEntry,
        reason: RegistrationRejection,
        holderOwnership: KeyHolderOwnership,
        holder: KeyHolder
    ) {
        if (!entry.pending) return
        entry.status = RegistrationStatus.REJECTED
        entry.ownership = if (holderOwnership == KeyHolderOwnership.CCR ||
            holderOwnership == KeyHolderOwnership.RELEASED
        ) {
            ResourceOwnership.NOT_CCR
        } else {
            ResourceOwnership.KEY_HOLDER
        }
        entry.reservationActive = false
        entry.rejectionReason = reason
        entry.reservation = null
        entry.resource = null
        entry.claim?.let { claim ->
            if (pendingClaims[claim] === entry) {
                pendingClaims.remove(claim)
            }
        }
        resources.remove(entry)
        entry.pending = false
        pendingRegistrations--
        entry.blocksSealing = holderOwnership != KeyHolderOwnership.CCR &&
            holderOwnership != KeyHolderOwnership.RELEASED
        entry.holder = if (entry.blocksSealing) holder else null
    }

    private fun resolveRejectedOwnership() {
        val unresolvedEntries = synchronized(lock) {
            registrationAttempts.mapNotNull { entry ->
                if (entry.blocksSealing) entry.holder?.let { entry to it } else null
            }
        }

        unresolvedEntries.forEach { (entry, holder) ->
            val holderOwnership = holder.ownership
            synchronized(lock) {
                if (!entry.blocksSealing || entry.holder !== holder) return@synchronized
                when (holderOwnership) {
                    KeyHolderOwnership.CCR, KeyHolderOwnership.RELEASED -> {
                        entry.ownership = ResourceOwnership.NOT_CCR
                        entry.blocksSealing = false
                        entry.holder = null
                    }
                    KeyHolderOwnership.HOLDER,
                    KeyHolderOwnership.TRANSFERRING,
                    KeyHolderOwnership.RELEASING -> entry.ownership = ResourceOwnership.KEY_HOLDER
                }
            }
        }
    }

    /** Atomically freezes the resource set. Returns false while registration is unresolved. */
    fun seal(noResourcesCreated: Boolean = false): Boolean {
        resolveRejectedOwnership()
        return synchronized(lock) {
            if (state == CandidateState.SEALED) return@synchronized true
            if (pendingRegistrations != 0 || registrationAttempts.any { it.blocksSealing }) {
                return@synchronized false
            }
            if (resources.isEmpty() != noResourcesCreated) return@synchronized false
            state = CandidateState.SEALED
            true
        }
    }

    /** Cleans only a sealed resource set; this stage deliberately does not retry failures. */
    fun cleanup(): CleanupOutcome {
        val work: List<RegistrationEntry>
        synchronized(lock) {
            if (state != CandidateState.SEALED || pendingRegistrations != 0) {
                return CleanupOutcome.NOT_READY
            }
            when (outcome) {
                CleanupOutcome.WIPED,
                CleanupOutcome.CLEANUP_NOT_REQUIRED,
                CleanupOutcome.WIPE_FAILED -> return outcome
                CleanupOutcome.WIPING -> return CleanupOutcome.WIPING
                CleanupOutcome.NOT_READY -> Unit
            }
            if (resources.isEmpty()) {
                outcome = CleanupOutcome.CLEANUP_NOT_REQUIRED
                return outcome
            }
            outcome = CleanupOutcome.WIPING
            work = resources
        }

        try {
            for (entry in work) {
                synchronized(lock) {
                    if (entry.cleanupStatus != ResourceCleanupStatus.NOT_ATTEMPTED) {
                        continue
                    }
                    entry.cleanupStatus = ResourceCleanupStatus.WIPING
                }

                var result = ResourceCleanupStatus.UNKNOWN
                try {
                    val resource = checkNotNull(entry.resource) { "Accepted resource is missing" }
                    result = resource.wipeAndVerify(wipeArray)
                } catch (_: Exception) {
                    result = ResourceCleanupStatus.UNKNOWN
                } finally {
                    synchronized(lock) { entry.cleanupStatus = result }
                }
            }
        } finally {
            synchronized(lock) {
                outcome = if (resources.all { it.cleanupStatus == ResourceCleanupStatus.CONFIRMED_CLEAN }) {
                    CleanupOutcome.WIPED
                } else {
                    CleanupOutcome.WIPE_FAILED
                }
            }
        }

        return synchronized(lock) { outcome }
    }

    /** Includes in-flight and rejected registration attempts; it never exposes resource bytes. */
    fun resourceSnapshots(): List<ResourceCleanupSnapshot> = synchronized(lock) {
        registrationAttempts.map { entry ->
            ResourceCleanupSnapshot(
                id = entry.id,
                version = entry.version,
                ownership = entry.ownership,
                registrationStatus = entry.status,
                reservationActive = entry.reservationActive,
                cleanupStatus = entry.cleanupStatus,
                rejectionReason = entry.rejectionReason
            )
        }
    }

    private class RegistrationEntry(
        val id: ResourceId,
        var holder: KeyHolder?,
        var version: ResourceVersion? = null,
        var claim: OwnershipClaim? = null,
        var resource: SecretResource? = null,
        var reservation: HolderReservation? = null,
        var status: RegistrationStatus = RegistrationStatus.RESERVED,
        var ownership: ResourceOwnership = ResourceOwnership.KEY_HOLDER,
        // True only after CCR records the reservation; this is not a live mirror of KeyHolder.
        var reservationActive: Boolean = false,
        var cleanupStatus: ResourceCleanupStatus = ResourceCleanupStatus.NOT_ATTEMPTED,
        var rejectionReason: RegistrationRejection? = null,
        var pending: Boolean = false,
        var blocksSealing: Boolean = false
    )
}

enum class CandidateState {
    BUILDING,
    SEALED
}

enum class RegistrationStatus {
    RESERVED,
    TRANSFER_PENDING,
    ACCEPTED,
    REJECTED
}
enum class CleanupOutcome {
    NOT_READY,
    WIPING,
    WIPED,
    WIPE_FAILED,
    CLEANUP_NOT_REQUIRED
}

enum class ResourceCleanupStatus {
    NOT_ATTEMPTED,
    WIPING,
    CONFIRMED_CLEAN,
    CONFIRMED_NOT_CLEAN,
    UNKNOWN
}

enum class ResourceOwnership {
    KEY_HOLDER,
    CCR,
    NOT_CCR
}

enum class RegistrationRejection {
    SEALED,
    NOT_OWNED,
    DUPLICATE_RESOURCE,
    ACTIVE_ACCESS,
    INTERRUPTED,
    RESERVATION_ABORTED
}

sealed interface RegistrationResult {
    data class Accepted(val resourceId: ResourceId, val resourceVersion: ResourceVersion) : RegistrationResult
    data class Rejected(val reason: RegistrationRejection, val resourceId: ResourceId) : RegistrationResult
}

data class ResourceCleanupSnapshot(
    val id: ResourceId,
    val version: ResourceVersion?,
    val ownership: ResourceOwnership,
    val registrationStatus: RegistrationStatus,
    val reservationActive: Boolean,
    val cleanupStatus: ResourceCleanupStatus,
    val rejectionReason: RegistrationRejection?
)
