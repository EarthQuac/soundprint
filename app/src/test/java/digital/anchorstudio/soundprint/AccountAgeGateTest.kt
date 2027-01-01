package digital.anchorstudio.soundprint

import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class AccountAgeGateTest {
    private val today = LocalDate.of(2027,1,1)
    @Test fun exactBirthdays() {
        assertEquals(GateStep.Policies,birthdayRoute(today.minusYears(18),today))
        assertEquals(GateStep.Guardian,birthdayRoute(today.minusYears(18).plusDays(1),today))
        assertEquals(GateStep.Guardian,birthdayRoute(today.minusYears(13),today))
        assertEquals(GateStep.Local,birthdayRoute(today.minusYears(13).plusDays(1),today))
    }
    @Test(expected=IllegalArgumentException::class)
    fun noFutureDates() { birthdayRoute(today.plusDays(1),today) }
    @Test fun separateChoices() {
        assertFalse(AccountChoices().complete)
        assertFalse(AccountChoices(terms=true).complete)
        assertFalse(AccountChoices(privacy=true).complete)
        val choices=AccountChoices(privacy=true,terms=true)
        assertTrue(choices.complete)
        assertFalse(choices.proof().containsKey("ageGate"))
        assertTrue(choices.proof(signup=true).containsKey("ageGate"))
    }
}
