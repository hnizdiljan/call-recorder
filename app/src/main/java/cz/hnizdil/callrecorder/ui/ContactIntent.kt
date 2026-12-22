package cz.hnizdil.callrecorder.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.ContactsContract.CommonDataKinds.Email
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.CommonDataKinds.StructuredPostal
import android.provider.ContactsContract.Contacts
import android.provider.ContactsContract.Intents.Insert
import android.widget.Toast
import cz.hnizdil.callrecorder.data.ContactDetails
import cz.hnizdil.callrecorder.i18n.tr
import java.time.LocalDate
import java.time.ZoneId

/** Formulář nového kontaktu předvyplněný z hovoru; uložení potvrdí uživatel v kontaktech. */
fun contactIntent(number: String, details: ContactDetails?, callAt: Long, zone: ZoneId = ZoneId.systemDefault()): Intent {
    val source = tr("Z hovoru {0}", momentLabel(callAt, LocalDate.EPOCH, zone))
    return Intent(Intent.ACTION_INSERT, Contacts.CONTENT_URI)
        .putExtra(Insert.PHONE, number)
        .putExtra(Insert.PHONE_TYPE, Phone.TYPE_MOBILE)
        // Po uložení se kontakty zavřou a uživatel je zpátky u hovoru.
        .putExtra("finishActivityOnSaveCompleted", true)
        .apply {
            if (details == null) return@apply
            details.name?.let { putExtra(Insert.NAME, it) }
            details.company?.let { putExtra(Insert.COMPANY, it) }
            details.jobTitle?.let { putExtra(Insert.JOB_TITLE, it) }
            // Číslo na dílnu nebo firemní e-mail by jinak kontakty označily jako domácí.
            details.phone?.let { putExtra(Insert.SECONDARY_PHONE, it).putExtra(Insert.SECONDARY_PHONE_TYPE, if (details.company == null) Phone.TYPE_OTHER else Phone.TYPE_WORK) }
            details.email?.let { putExtra(Insert.EMAIL, it).putExtra(Insert.EMAIL_TYPE, if (details.company == null) Email.TYPE_OTHER else Email.TYPE_WORK) }
            details.address?.let { putExtra(Insert.POSTAL, it).putExtra(Insert.POSTAL_TYPE, if (details.company == null) StructuredPostal.TYPE_OTHER else StructuredPostal.TYPE_WORK) }
            putExtra(Insert.NOTES, listOfNotNull(details.note, source).joinToString("\n"))
        }
}

fun Context.createContact(number: String, details: ContactDetails?, callAt: Long) {
    try {
        startActivity(contactIntent(number, details, callAt))
    } catch (e: ActivityNotFoundException) {
        Toast.makeText(this, tr("V telefonu nejsou žádné kontakty"), Toast.LENGTH_LONG).show()
    }
}
