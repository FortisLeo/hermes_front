package com.rishitgoklani.hermes_front_mobile.domain.remote

import com.rishitgoklani.hermes_front_mobile.domain.HermesConfig
import kotlinx.coroutines.CancellationException

sealed interface HermesProbeResult {
    data class Ok(val version: String) : HermesProbeResult
    /** [reason] is written for the user. */
    data class Failed(val reason: String) : HermesProbeResult
}

/** Port: can the phone reach the Hermes API server, and does it accept the key. Never throws except on cancellation. */
fun interface HermesProbe { suspend fun probe(config: HermesConfig): HermesProbeResult }

enum class CheckOutcome { Passed, Failed, Warning, Skipped }

data class CheckLine(val title: String, val outcome: CheckOutcome, val detail: String)

/** Use case: test both directions, phone to Hermes (chat) and Hermes to phone (tools through the relay), and say plainly what is wrong. */
class TestRemoteConnection(private val hermes: HermesProbe, private val relay: RelayConnector, private val handle: suspend (String) -> String) {

    suspend operator fun invoke(config: HermesConfig, target: RelayTarget?): List<CheckLine> = listOf(toHermes(config)) + toPhone(config, target)

    private suspend fun toHermes(config: HermesConfig): CheckLine {
        fun line(o: CheckOutcome, d: String) = CheckLine(TO_HERMES, o, d)
        if (config.baseUrl.isBlank()) return line(CheckOutcome.Skipped, "No Hermes address. Without Hermes, Gemini Live still works on its own.")
        (TransportPolicy.check(config.baseUrl, config.allowPrivateCleartext, setOf("http", "https")) as? TransportVerdict.Refused)?.let { return line(CheckOutcome.Failed, it.reason) }
        if (config.apiKey.isBlank()) return line(CheckOutcome.Failed, "Enter the Hermes API key (API_SERVER_KEY on the Hermes machine).")
        return when (val r = hermes.probe(config)) {
            is HermesProbeResult.Ok -> line(CheckOutcome.Passed, "Hermes answered and accepted the key." + if (r.version.isNotBlank()) " Version ${r.version}." else "")
            is HermesProbeResult.Failed -> line(CheckOutcome.Failed, r.reason)
        }
    }

    private suspend fun toPhone(config: HermesConfig, target: RelayTarget?): List<CheckLine> {
        fun line(o: CheckOutcome, d: String) = CheckLine(TO_PHONE, o, d)
        if (target == null) return listOf(
            if (TransportPolicy.isLoopbackUrl(config.baseUrl)) line(CheckOutcome.Skipped, "The relay is off. A Hermes on this phone uses the local bridge, which needs no relay.")
            else line(CheckOutcome.Warning, "The relay is off, so a Hermes on another machine can chat but cannot use the phone's tools.")
        )
        target.problem()?.let { return listOf(line(CheckOutcome.Failed, it)) }
        val check = try { relay.check(target, handle) } catch (e: CancellationException) { throw e } catch (e: Exception) {
            return listOf(line(CheckOutcome.Failed, ConnectionProblems.explain(e, "the relay")))
        }
        if (!check.phoneAnswered) return listOf(line(CheckOutcome.Failed, "The relay reached the phone but did not get its tool list. Check that both use the same token."))
        val back = line(CheckOutcome.Passed, "The relay asked this phone for its tools and got ${check.tools}.")
        val live = if (check.linkConnected) null else CheckLine("Live link", CheckOutcome.Warning, "The test worked, but the lasting connection is not up yet. Switch the relay on and save.")
        val plugin = if (check.hermesSeenSecondsAgo == null)
            CheckLine("Hermes tools", CheckOutcome.Warning, "Hermes has not asked for the phone's tools yet. Enable the deskbot-remote plugin and restart the Hermes gateway while the app is connected.")
        else CheckLine("Hermes tools", CheckOutcome.Passed, "Hermes last asked for the tools ${check.hermesSeenSecondsAgo} seconds ago.")
        return listOfNotNull(back, live, plugin)
    }

    companion object { const val TO_HERMES = "Phone to Hermes"; const val TO_PHONE = "Hermes to phone" }
}
