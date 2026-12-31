package digital.anchorstudio.soundprint

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ProCelebrationTest {
    private val lifetime = SoundprintProStatus(hasPro = true, source = "lifetime", isLifetime = true)

    @Test fun onlyActiveLifetimePurchaseUpdatesCelebrate() {
        val update = PlayDelivery.PURCHASE_UPDATE
        assertTrue(update.shouldCelebrate(lifetime, voided = false))
        assertFalse(update.shouldCelebrate(lifetime, voided = true))
        assertFalse(update.shouldCelebrate(SoundprintProStatus(), voided = false))
        val founder = SoundprintProStatus(hasPro = true, source = "founder", isFounder = true)
        assertFalse(update.shouldCelebrate(founder, voided = false))
        assertFalse(PlayDelivery.RESTORE.shouldCelebrate(lifetime, voided = false))
        assertFalse(PlayDelivery.RESUME.shouldCelebrate(lifetime, voided = false))
    }

    @Test fun founderClaimAndDistinctPurchasesCelebrateOnceEach() {
        val app = RuntimeEnvironment.getApplication()
        val model = SoundprintProCelebrationViewModel(app)
        model.onFounderAccessClaimed("account")
        assertTrue(model.showProCelebration)
        model.dismiss()

        model.onPurchaseAcknowledged("first-order")
        assertTrue(model.showProCelebration)
        model.dismiss()

        val recreated = SoundprintProCelebrationViewModel(app)
        recreated.onPurchaseAcknowledged("first-order")
        assertFalse(recreated.showProCelebration)
        recreated.onPurchaseAcknowledged("second-order")
        assertTrue(recreated.showProCelebration)
    }
}
