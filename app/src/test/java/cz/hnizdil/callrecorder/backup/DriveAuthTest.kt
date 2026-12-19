package cz.hnizdil.callrecorder.backup

import com.google.android.gms.common.api.CommonStatusCodes
import cz.hnizdil.callrecorder.processing.ServiceException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DriveAuthTest {
    /** Skutečná odpověď telefonu bez založeného projektu: obecný kód 8, důvod je jen v textu. */
    @Test
    fun unknownAppIsNotReportedAsConnectionProblem() {
        val problem = signInProblem(CommonStatusCodes.INTERNAL_ERROR, "8: Unknown error [status=UNREGISTERED_ON_API_CONSOLE]")
        assertTrue(problem is ServiceException.Rejected)
        assertEquals(signInProblem(CommonStatusCodes.DEVELOPER_ERROR, null).message, problem.message)
    }

    /** Když text důvod neobsahuje, nesmí hláška tvrdit, že jde o spojení; na pozadí se to ale zkusí znovu. */
    @Test
    fun internalErrorMentionsProject() {
        val problem = signInProblem(CommonStatusCodes.INTERNAL_ERROR, null)
        assertTrue(problem is ServiceException.Temporary)
        assertTrue(problem.message!!, "projekt Google" in problem.message!!)
    }

    @Test
    fun networkErrorIsTemporary() {
        val problem = signInProblem(CommonStatusCodes.NETWORK_ERROR, "7: ")
        assertTrue(problem is ServiceException.Temporary)
        assertEquals("Spojení s Googlem se přerušilo", problem.message)
    }
}
