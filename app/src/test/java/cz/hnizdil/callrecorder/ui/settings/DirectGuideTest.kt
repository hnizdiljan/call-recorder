package cz.hnizdil.callrecorder.ui.settings

import cz.hnizdil.callrecorder.direct.PhoneCheck
import org.junit.Assert.assertEquals
import org.junit.Test

class DirectGuideTest {
    private val nothing = PhoneCheck(wifi = false, developer = false, usb = false, wireless = false)

    @Test
    fun goesStepByStep() {
        var phone = nothing
        assertEquals(GuideStep.WIFI, currentStep(phone, emptyList()))
        phone = phone.copy(wifi = true)
        assertEquals(GuideStep.DEVELOPER, currentStep(phone, emptyList()))
        phone = phone.copy(developer = true)
        assertEquals(GuideStep.USB, currentStep(phone, emptyList()))
        phone = phone.copy(usb = true)
        assertEquals(GuideStep.WIRELESS, currentStep(phone, emptyList()))
        phone = phone.copy(wireless = true)
        assertEquals(GuideStep.PAIR, currentStep(phone, emptyList()))
    }

    /** Android 17 na Pixelu hlásil vývojářské možnosti vypnuté, i když zapnuté byly. */
    @Test
    fun wronglyReportedDeveloperOptionsDoNotBlock() {
        val phone = nothing.copy(wifi = true)
        assertEquals(GuideStep.USB, currentStep(phone, listOf(GuideStep.DEVELOPER)))
        assertEquals("ladění bez nich zapnout nejde", GuideStep.WIRELESS, currentStep(phone.copy(usb = true), emptyList()))
    }

    /** Co mezitím přestalo platit, se musí zařídit znovu. */
    @Test
    fun lostWifiReturnsToFirstStep() =
        assertEquals(GuideStep.WIFI, currentStep(PhoneCheck(wifi = false, developer = true, usb = true, wireless = true), emptyList()))
}
