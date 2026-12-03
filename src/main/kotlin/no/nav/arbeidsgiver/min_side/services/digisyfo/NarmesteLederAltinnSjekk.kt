package no.nav.arbeidsgiver.min_side.services.digisyfo

import io.ktor.server.application.*
import io.ktor.server.plugins.di.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import no.nav.arbeidsgiver.min_side.infrastruktur.EngangsjobbRepository
import no.nav.arbeidsgiver.min_side.infrastruktur.Health
import no.nav.arbeidsgiver.min_side.services.altinn.AltinnTilganger
import no.nav.arbeidsgiver.min_side.services.altinn.AltinnTilgangerM2MClient
import org.slf4j.LoggerFactory
import java.util.concurrent.atomic.AtomicInteger

/**
 * Engangsjobb som teller hvor mange nærmeste ledere som også har Altinn-tilganger i virksomheten
 * de er nærmeste leder for. Brukes for å anslå hvor mange som vil få duplikate saker/varsler
 * dersom team esyfo produserer på samme merkelapp («Sykmelding») som team Haag.
 *
 * Telles både per kobling (nærmeste leder + virksomhet) og per unike nærmeste leder.
 * En leder telles i en kategori dersom minst én av virksomhetene lederen er nærmeste leder for treffer.
 */
class NarmesteLederAltinnSjekk(
    private val digisyfoRepository: DigisyfoRepository,
    private val altinnTilgangerM2MClient: AltinnTilgangerM2MClient,
) {
    companion object {
        const val JOBBNAVN = "narmeste-leder-altinn-sjekk"
        const val SYKMELDING = "nav_sykepenger_sykmelding"
        const val INNTEKTSMELDING = "nav_sykepenger_inntektsmelding"
    }

    private val log = LoggerFactory.getLogger(javaClass)

    data class Telling(
        val totalt: Int = 0,
        val kunNærmesteLeder: Int = 0,
        val harSykmelding: Int = 0,
        val harInntektsmelding: Int = 0,
        val harSykmeldingOgInntektsmelding: Int = 0,
        val harMinstEnTilgang: Int = 0,
        val feilet: Int = 0,
    )

    data class Resultat(
        val perKobling: Telling,
        val perLeder: Telling,
    )

    private data class Kategorier(
        val harSykmelding: Boolean,
        val harInntektsmelding: Boolean,
        val harMinstEnTilgang: Boolean,
    )

    private sealed interface LederResultat {
        data class Ok(val perVirksomhet: List<Kategorier>) : LederResultat
        data class Feilet(val antallKoblinger: Int) : LederResultat
    }

    suspend fun kjør(parallellitet: Int): Resultat {
        val koblingerPerLeder = digisyfoRepository.alleNærmesteLederKoblinger()
            .groupBy({ it.nærmesteLederFnr }, { it.virksomhetsnummer })
        val antallLedere = koblingerPerLeder.size
        log.info("NarmesteLederAltinnSjekk: starter for {} nærmeste ledere med parallellitet {}", antallLedere, parallellitet)

        val semaphore = Semaphore(parallellitet)
        val ferdige = AtomicInteger(0)

        val lederResultater = coroutineScope {
            koblingerPerLeder.map { (fnr, virksomheter) ->
                async {
                    semaphore.withPermit {
                        sjekkLeder(fnr, virksomheter).also {
                            val n = ferdige.incrementAndGet()
                            if (n % 1000 == 0) {
                                log.info("NarmesteLederAltinnSjekk: {}/{} ledere sjekket", n, antallLedere)
                            }
                        }
                    }
                }
            }.awaitAll()
        }

        return Resultat(
            perKobling = tellPerKobling(lederResultater),
            perLeder = tellPerLeder(lederResultater),
        ).also {
            log.info("NarmesteLederAltinnSjekk: ferdig. per kobling: {}", it.perKobling)
            log.info("NarmesteLederAltinnSjekk: ferdig. per leder: {}", it.perLeder)
        }
    }

    private suspend fun sjekkLeder(fnr: String, virksomheter: List<String>): LederResultat {
        if (Health.terminating) throw IllegalStateException("Appen avsluttes, avbryter NarmesteLederAltinnSjekk")
        val tilganger = try {
            altinnTilgangerM2MClient.hentAltinnTilganger(fnr)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.warn("NarmesteLederAltinnSjekk: oppslag mot altinn-tilganger feilet: {}", e.javaClass.canonicalName)
            return LederResultat.Feilet(virksomheter.size)
        }
        if (tilganger.isError) return LederResultat.Feilet(virksomheter.size)
        return LederResultat.Ok(virksomheter.map { kategoriser(tilganger, it) })
    }

    private fun kategoriser(tilganger: AltinnTilganger, virksomhetsnummer: String): Kategorier {
        val tilgangerIVirksomhet = tilganger.orgNrTilTilganger[virksomhetsnummer].orEmpty()
        return Kategorier(
            harSykmelding = SYKMELDING in tilgangerIVirksomhet,
            harInntektsmelding = INNTEKTSMELDING in tilgangerIVirksomhet,
            harMinstEnTilgang = tilgangerIVirksomhet.isNotEmpty(),
        )
    }

    private fun tellPerKobling(resultater: List<LederResultat>): Telling {
        val ok = resultater.filterIsInstance<LederResultat.Ok>().flatMap { it.perVirksomhet }
        val feilet = resultater.filterIsInstance<LederResultat.Feilet>().sumOf { it.antallKoblinger }
        return telling(ok, feilet)
    }

    private fun tellPerLeder(resultater: List<LederResultat>): Telling {
        val ok = resultater.filterIsInstance<LederResultat.Ok>().map { leder ->
            Kategorier(
                harSykmelding = leder.perVirksomhet.any { it.harSykmelding },
                harInntektsmelding = leder.perVirksomhet.any { it.harInntektsmelding },
                harMinstEnTilgang = leder.perVirksomhet.any { it.harMinstEnTilgang },
            )
        }
        val feilet = resultater.count { it is LederResultat.Feilet }
        return telling(ok, feilet)
    }

    private fun telling(ok: List<Kategorier>, feilet: Int) = Telling(
        totalt = ok.size + feilet,
        kunNærmesteLeder = ok.count { !it.harMinstEnTilgang },
        harSykmelding = ok.count { it.harSykmelding },
        harInntektsmelding = ok.count { it.harInntektsmelding },
        harSykmeldingOgInntektsmelding = ok.count { it.harSykmelding && it.harInntektsmelding },
        harMinstEnTilgang = ok.count { it.harMinstEnTilgang },
        feilet = feilet,
    )
}

/**
 * Starter [NarmesteLederAltinnSjekk] dersom NARMESTE_LEDER_ALTINN_SJEKK=true.
 * Jobben reserveres i tabellen engangsjobb, slik at kun én pod kjører den, og kun én gang.
 * Dersom jobben feiler eller avbrytes (f.eks. ved nedstenging av poden) frigis reservasjonen,
 * slik at en pod kan forsøke på nytt ved neste oppstart.
 */
suspend fun Application.startNarmesteLederAltinnSjekk(scope: CoroutineScope) {
    if (System.getenv("NARMESTE_LEDER_ALTINN_SJEKK") != "true") return

    val parallellitet = 10
    val engangsjobbRepository = dependencies.resolve<EngangsjobbRepository>()
    val sjekk = NarmesteLederAltinnSjekk(
        digisyfoRepository = dependencies.resolve<DigisyfoRepository>(),
        altinnTilgangerM2MClient = dependencies.resolve<AltinnTilgangerM2MClient>(),
    )
    scope.launch {
        kjørEngangsjobb(engangsjobbRepository, NarmesteLederAltinnSjekk.JOBBNAVN) {
            sjekk.kjør(parallellitet)
        }
    }
}

internal suspend fun kjørEngangsjobb(
    engangsjobbRepository: EngangsjobbRepository,
    navn: String,
    jobb: suspend () -> Unit,
) {
    val log = LoggerFactory.getLogger("Engangsjobb")
    if (!engangsjobbRepository.reserver(navn)) {
        log.info("Engangsjobb {} er allerede kjørt eller kjøres av en annen pod. Hopper over.", navn)
        return
    }
    try {
        jobb()
    } catch (e: Throwable) {
        if (e is CancellationException) {
            log.warn("Engangsjobb {} ble avbrutt. Frigir reservasjonen.", navn)
        } else {
            log.error("Engangsjobb {} feilet. Frigir reservasjonen.", navn, e)
        }
        withContext(NonCancellable) {
            engangsjobbRepository.frigi(navn)
        }
        if (e is CancellationException || e !is Exception) throw e
    }
}
