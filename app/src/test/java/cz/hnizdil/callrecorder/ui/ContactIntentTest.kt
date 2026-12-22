package cz.hnizdil.callrecorder.ui

import android.provider.ContactsContract.CommonDataKinds.Email
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.Intents.Insert
import cz.hnizdil.callrecorder.data.ContactDetails
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ContactIntentTest {
    private val prague = ZoneId.of("Europe/Prague")

    @Test
    fun formIsFilledFromTheCall() = with(
        contactIntent("+420777123456", ContactDetails("Petr Malý", "Teplo", "topenář", "602111222", "petr@teplo.cz", "Dlouhá 5, Brno", "Opravuje kotel."), 1_797_585_300_000, prague),
    ) {
        assertEquals("+420777123456", getStringExtra(Insert.PHONE))
        assertEquals("Petr Malý", getStringExtra(Insert.NAME))
        assertEquals("Teplo", getStringExtra(Insert.COMPANY))
        assertEquals("topenář", getStringExtra(Insert.JOB_TITLE))
        assertEquals("602111222", getStringExtra(Insert.SECONDARY_PHONE))
        assertEquals("petr@teplo.cz", getStringExtra(Insert.EMAIL))
        assertEquals("Dlouhá 5, Brno", getStringExtra(Insert.POSTAL))
        assertEquals("Opravuje kotel.\nZ hovoru 18. 12. 2026 10:15", getStringExtra(Insert.NOTES))
        assertEquals("údaje z firmy nejsou „domů“", Phone.TYPE_WORK, getIntExtra(Insert.SECONDARY_PHONE_TYPE, -1))
        assertEquals(Email.TYPE_WORK, getIntExtra(Insert.EMAIL_TYPE, -1))
    }

    @Test
    fun withoutDetailsOnlyTheNumberIsFilled() = with(contactIntent("777123456", null, 0, prague)) {
        assertEquals("777123456", getStringExtra(Insert.PHONE))
        assertFalse(hasExtra(Insert.NAME) || hasExtra(Insert.NOTES))
    }
}
