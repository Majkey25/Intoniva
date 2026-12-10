package com.tuneitall.tuner

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import com.google.android.play.agesignals.AgeSignalsAccessRequest
import com.google.android.play.agesignals.AgeSignalsAccessResult
import com.google.android.play.agesignals.AgeSignalsException
import com.google.android.play.agesignals.AgeSignalsManager
import com.google.android.play.agesignals.AgeSignalsRequest
import com.google.android.play.agesignals.AgeSignalsResult
import com.google.android.play.agesignals.ApplicableAgeFeaturesRequest
import com.google.android.play.agesignals.ApplicableAgeFeaturesResult
import com.google.android.play.agesignals.model.AgeSignalsErrorCode
import com.google.android.play.agesignals.model.AgeSignalsStatus
import com.google.android.play.agesignals.model.ApplicableAgeFeature
import com.google.android.play.agesignals.testing.FakeAgeSignalsManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlayAgeSignalsTest {
    @Test
    fun requestsOnlyMandatorySignalsAndUsesOnlyCompleteRanges() {
        val cases = listOf(
            SignalCase(mandatory = false, AgeSignalsStatus.SHARED, 18, null, AgeSignalCheck.Unavailable),
            SignalCase(true, AgeSignalsStatus.VERIFICATION_REQUIRED, null, null, AgeSignalCheck.VerificationRequired),
            SignalCase(true, AgeSignalsStatus.NOT_SHARED, null, null, AgeSignalCheck.Unavailable),
            SignalCase(true, null, null, null, AgeSignalCheck.Unavailable),
            SignalCase(true, AgeSignalsStatus.SHARED, null, null, AgeSignalCheck.Unavailable),
            SignalCase(true, AgeSignalsStatus.SHARED, 13, 15, AgeSignalCheck.Received),
            SignalCase(true, AgeSignalsStatus.SHARED, 18, null, AgeSignalCheck.Received),
            SignalCase(true, AgeSignalsStatus.SHARED, 18, 15, AgeSignalCheck.Unavailable),
        )

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            for (case in cases) {
                val fake = configuredManager(case)
                var accessRequests = 0
                var signalReads = 0
                val manager = object : AgeSignalsManager by fake {
                    override fun requestAgeSignalsAccess(request: AgeSignalsAccessRequest): Task<AgeSignalsAccessResult> {
                        accessRequests++
                        return fake.requestAgeSignalsAccess(request)
                    }

                    override fun checkAgeSignals(request: AgeSignalsRequest): Task<AgeSignalsResult> {
                        signalReads++
                        return fake.checkAgeSignals(request)
                    }
                }

                assertEquals(case.expected, outcome(scenario, manager))
                assertEquals(if (case.mandatory) 1 else 0, accessRequests)
                assertEquals(if (case.mandatory && case.status == AgeSignalsStatus.SHARED) 1 else 0, signalReads)
            }
        }
    }

    @Test
    fun transientEligibilityFailureRetriesAndStillRequestsTheSignal() {
        val fake = configuredManager(SignalCase(true, AgeSignalsStatus.SHARED, 18, null, AgeSignalCheck.Received))
        var eligibilityCalls = 0
        val manager = object : AgeSignalsManager by fake {
            override fun getApplicableAgeFeatures(request: ApplicableAgeFeaturesRequest): Task<ApplicableAgeFeaturesResult> {
                eligibilityCalls++
                return if (eligibilityCalls == 1) {
                    Tasks.forException(AgeSignalsException(AgeSignalsErrorCode.NETWORK_ERROR))
                } else {
                    fake.getApplicableAgeFeatures(request)
                }
            }
        }

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            assertEquals(AgeSignalCheck.Received, outcome(scenario, manager))
            assertEquals(2, eligibilityCalls)
        }
    }

    private fun configuredManager(case: SignalCase): FakeAgeSignalsManager = FakeAgeSignalsManager().apply {
        val features = if (case.mandatory) setOf(ApplicableAgeFeature.MANDATORY_SHARING) else emptySet()
        setNextApplicableAgeFeaturesResult(ApplicableAgeFeaturesResult.builder().setFeatures(features).build())
        val access = AgeSignalsAccessResult.builder()
        case.status?.let(access::setAgeSignalsStatus)
        setNextAgeSignalsAccessResult(access.build())
        val age = AgeSignalsResult.builder()
        case.lower?.let(age::setAgeLower)
        case.upper?.let(age::setAgeUpper)
        setNextAgeSignalsResult(age.build())
    }

    private fun outcome(scenario: ActivityScenario<MainActivity>, manager: AgeSignalsManager): AgeSignalCheck {
        lateinit var activity: MainActivity
        scenario.onActivity { activity = it }
        return runBlocking {
            withContext(Dispatchers.Main) { requestPlayAgeSignal(activity, manager) }
        }
    }

    private data class SignalCase(
        val mandatory: Boolean,
        val status: Int?,
        val lower: Int?,
        val upper: Int?,
        val expected: AgeSignalCheck,
    )
}
