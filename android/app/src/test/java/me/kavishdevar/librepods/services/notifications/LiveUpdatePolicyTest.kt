package me.kavishdevar.librepods.services.notifications

import me.kavishdevar.librepods.data.Battery
import me.kavishdevar.librepods.data.BatteryComponent
import me.kavishdevar.librepods.data.BatteryStatus
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveUpdatePolicyTest {
    private var time = 1_000_000L
    private val policy = LiveUpdatePolicy { time }

    private fun buds(left: Int, right: Int, status: Int = BatteryStatus.NOT_CHARGING) = listOf(
        Battery(BatteryComponent.LEFT, left, status), Battery(BatteryComponent.RIGHT, right, status)
    )

    private fun case(level: Int, status: Int = BatteryStatus.NOT_CHARGING) =
        listOf(Battery(BatteryComponent.CASE, level, status))

    @Test
    fun `a connection pops up once`() {
        assertTrue(policy.onConnected())
        repeat(50) { assertFalse(policy.onConnected()) }
    }

    @Test
    fun `short dropouts stay silent`() {
        policy.onConnected()
        repeat(10) {
            policy.onDisconnected()
            time += 3_000
            assertFalse(policy.onConnected())
        }
    }

    @Test
    fun `repeated disconnect signals do not extend the grace period`() {
        policy.onConnected()
        policy.onDisconnected()
        time += 4_000
        policy.onDisconnected()
        time += 2_000
        assertTrue(policy.onConnected())
    }

    @Test
    fun `connecting for playback stays silent but the next connection does not`() {
        policy.onPlayback()
        time += 2_000
        assertFalse(policy.onConnected())
        policy.onDisconnected()
        time += 20_000
        assertTrue(policy.onConnected())
    }

    @Test
    fun `connecting again soon without playback pops up`() {
        policy.onConnected()
        policy.onDisconnected()
        time += 10_000
        assertTrue(policy.onConnected())
    }

    @Test
    fun `playback long before connecting does not matter`() {
        policy.onPlayback()
        time += 60_000
        assertTrue(policy.onConnected())
    }

    @Test
    fun `mode reported after connecting is not a change`() {
        policy.onConnected()
        assertFalse(policy.onListeningMode(2))
        assertFalse(policy.onListeningMode(2))
        assertTrue(policy.onListeningMode(3))
        assertFalse(policy.onListeningMode(3))
    }

    @Test
    fun `mode changed elsewhere between two connections stays silent`() {
        policy.onConnected()
        policy.onListeningMode(2)
        policy.onDisconnected()
        policy.onConnected()
        assertFalse(policy.onListeningMode(3))
    }

    @Test
    fun `mode set on the phone stays silent`() {
        policy.onConnected()
        policy.onListeningMode(2)
        policy.onModeSetFromPhone()
        assertFalse(policy.onListeningMode(3))
        time += 10_000
        assertTrue(policy.onListeningMode(4))
    }

    @Test
    fun `low battery fires once for both buds and survives reconnects`() {
        assertTrue(policy.onBudsBattery(buds(15, 40)))
        assertFalse(policy.onBudsBattery(buds(14, 15)))
        policy.onConnected()
        policy.onDisconnected()
        assertFalse(policy.onBudsBattery(buds(13, 14)))
        assertFalse(policy.onBudsBattery(buds(20, 20)))
        assertFalse(policy.onBudsBattery(buds(15, 15)))
    }

    @Test
    fun `low battery fires again after charging`() {
        assertTrue(policy.onBudsBattery(buds(10, 10)))
        assertFalse(policy.onBudsBattery(buds(60, 60)))
        assertTrue(policy.onBudsBattery(buds(15, 60)))
    }

    @Test
    fun `charging, absent and unknown parts never warn`() {
        assertFalse(policy.onBudsBattery(buds(5, 5, BatteryStatus.CHARGING)))
        assertFalse(policy.onBudsBattery(buds(0, 0, BatteryStatus.DISCONNECTED)))
        assertFalse(policy.onBudsBattery(buds(0, 0, BatteryStatus.UNKNOWN)))
        assertFalse(policy.onCaseBattery(case(0, BatteryStatus.UNKNOWN)))
        assertTrue(policy.onCaseBattery(case(12)))
        assertFalse(policy.onCaseBattery(case(12)))
    }
}
