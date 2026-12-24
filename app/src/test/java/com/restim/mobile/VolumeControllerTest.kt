package com.restim.mobile

import com.restim.mobile.engine.EngineAxes
import com.restim.mobile.engine.VolumeController
import com.restim.mobile.math.Clock
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

/** 音量渐变 / 缓慢启动 / 暂停衰减逻辑的单元测试（对应原版 VolumeControlWidget）。 */
class VolumeControllerTest {

    @After
    fun tearDown() {
        Clock.testTime = null
    }

    @Test
    fun rampIncrementsLikeOriginal() {
        Clock.testTime = 1000.0
        val axes = EngineAxes()
        val vc = VolumeController(
            axes = axes,
            initialMasterPercent = 10.0,
            rampEnabled = true,
            rampTargetPercent = 100.0,
            rampRatePerMin = 1.0,
            inactivityThreshold = 2.0,
            inactivityRampTime = 3.0,
            inactivityReducePercent = 0.0,
            slowStartTime = 1.0,
        )
        // 原版公式每 100ms 增加量很小，需要余数累积：25 个 tick 后仍为 10.00，50 个 tick 后为 10.01
        repeat(10) { vc.timeout(0.1) }
        assertEquals(10.0, vc.masterVolumePercent, 1e-9)
        repeat(40) { vc.timeout(0.1) }
        assertEquals(10.01, vc.masterVolumePercent, 1e-9)
        // 主音量轴被同步更新（10.01%）
        assertEquals(0.1001, axes.masterVolume.lastValue(), 1e-9)
    }

    @Test
    fun slowStartRampsToFull() {
        Clock.testTime = 1000.0
        val axes = EngineAxes()
        val vc = VolumeController(axes, 10.0, false, 100.0, 1.0, 2.0, 3.0, 0.0, 1.0)
        vc.setPlayState(true)
        repeat(5) { vc.timeout(0.1) }
        // 缓慢启动 1 秒：0.5 秒后为 50%
        assertEquals(50, vc.display().inactivityPercent)
        repeat(6) { vc.timeout(0.1) }
        assertEquals(100, vc.display().inactivityPercent)
        // 停止后缓慢启动清零
        vc.setPlayState(false)
        vc.timeout(0.1)
        assertEquals(0, axes.inactivityVolume.lastValue().toInt())
    }

    @Test
    fun inactivityReducesVolumeWhenAxesIdle() {
        Clock.testTime = 1000.0
        val axes = EngineAxes()
        val vc = VolumeController(axes, 10.0, false, 100.0, 1.0, 2.0, 1.0, 50.0, 0.0)
        vc.setPlayState(true)
        // slow start 时间设为 0 -> 立刻达到 1
        vc.timeout(0.1)
        assertEquals(100, vc.display().inactivityPercent)
        // 超过静止阈值 2 秒且轴没有变化，音量按 50%/s 衰减
        Clock.testTime = 1005.0
        vc.timeout(0.1)
        assertEquals(95, vc.display().inactivityPercent)
        // 轴发生变化后重新活跃，音量回升（时间前进以越过 1/30s 的轴平滑）
        axes.alpha.add(0.5)
        Clock.testTime = 1005.05
        vc.timeout(0.1)
        assertEquals(100, vc.display().inactivityPercent)
    }
}
