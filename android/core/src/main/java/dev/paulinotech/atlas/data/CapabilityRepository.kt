package dev.paulinotech.atlas.data

import dev.paulinotech.atlas.model.RadioCapability

/** Capability/state inspection only; does not authorize or start RF acquisition. */
interface CapabilityRepository {
    suspend fun snapshot(): List<RadioCapability>
}
