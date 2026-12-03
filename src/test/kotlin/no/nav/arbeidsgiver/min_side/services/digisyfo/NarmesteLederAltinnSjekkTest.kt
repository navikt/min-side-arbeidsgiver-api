package no.nav.arbeidsgiver.min_side.services.digisyfo

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import no.nav.arbeidsgiver.min_side.AltinnTilgangerMock
import no.nav.arbeidsgiver.min_side.infrastruktur.EngangsjobbRepository
import no.nav.arbeidsgiver.min_side.services.altinn.AltinnTilganger
import no.nav.arbeidsgiver.min_side.services.altinn.AltinnTilgangerM2MClient
import no.nav.arbeidsgiver.min_side.services.digisyfo.DigisyfoRepository.NærmesteLederKobling
import no.nav.arbeidsgiver.min_side.services.digisyfo.NarmesteLederAltinnSjekk.Companion.INNTEKTSMELDING
import no.nav.arbeidsgiver.min_side.services.digisyfo.NarmesteLederAltinnSjekk.Companion.SYKMELDING
import no.nav.arbeidsgiver.min_side.services.digisyfo.NarmesteLederAltinnSjekk.Telling
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NarmesteLederAltinnSjekkTest {

    @Test
    fun `teller koblinger og ledere per kategori`() = runTest {
        val koblinger = listOf(
            // leder1: ingen tilganger i noen virksomhet
            NærmesteLederKobling("leder1", "100000001"),
            // leder2: sykmelding i én virksomhet, ingenting i en annen
            NærmesteLederKobling("leder2", "200000001"),
            NærmesteLederKobling("leder2", "200000002"),
            // leder3: inntektsmelding
            NærmesteLederKobling("leder3", "300000001"),
            // leder4: begge
            NærmesteLederKobling("leder4", "400000001"),
            // leder5: annen tilgang, men har sykmelding i en virksomhet hen ikke er leder for
            NærmesteLederKobling("leder5", "500000001"),
            // leder6: oppslaget feiler
            NærmesteLederKobling("leder6", "600000001"),
            NærmesteLederKobling("leder6", "600000002"),
        )
        val tilganger = mapOf(
            "leder1" to AltinnTilgangerMock.empty,
            "leder2" to AltinnTilgangerMock.medTilganger(orgnr = "200000001", ressurs = SYKMELDING),
            "leder3" to AltinnTilgangerMock.medTilganger(orgnr = "300000001", ressurs = INNTEKTSMELDING),
            "leder4" to AltinnTilgangerMock.medTilganger(
                AltinnTilgangerMock.medTilgang(orgnr = "400000001", ressurs = SYKMELDING).let {
                    it.copy(underenheter = it.underenheter.map { u -> u.copy(altinn3Tilganger = setOf(SYKMELDING, INNTEKTSMELDING)) })
                }
            ),
            "leder5" to AltinnTilgangerMock.medTilganger(
                AltinnTilgangerMock.medTilgang(orgnr = "500000001", ressurs = "nav_annen_tilgang"),
                AltinnTilgangerMock.medTilgang(orgnr = "599999999", ressurs = SYKMELDING),
            ),
        )

        val resultat = NarmesteLederAltinnSjekk(
            digisyfoRepository = FakeDigisyfoRepository(koblinger),
            altinnTilgangerM2MClient = object : AltinnTilgangerM2MClient {
                override suspend fun hentAltinnTilganger(fnr: String): AltinnTilganger =
                    tilganger[fnr] ?: throw RuntimeException("feilet")
            },
        ).kjør(parallellitet = 2)

        assertEquals(
            Telling(
                totalt = 8,
                kunNærmesteLeder = 2, // leder1, leder2/200000002
                harSykmelding = 2, // leder2/200000001, leder4
                harInntektsmelding = 2, // leder3, leder4
                harSykmeldingOgInntektsmelding = 1, // leder4
                harMinstEnTilgang = 4, // leder2/200000001, leder3, leder4, leder5
                feilet = 2,
            ),
            resultat.perKobling,
        )
        assertEquals(
            Telling(
                totalt = 6,
                kunNærmesteLeder = 1, // leder1
                harSykmelding = 2, // leder2, leder4
                harInntektsmelding = 2, // leder3, leder4
                harSykmeldingOgInntektsmelding = 1, // leder4
                harMinstEnTilgang = 4, // leder2, leder3, leder4, leder5
                feilet = 1, // leder6
            ),
            resultat.perLeder,
        )
    }

    @Test
    fun `isError fra altinn-tilganger telles som feilet`() = runTest {
        val resultat = NarmesteLederAltinnSjekk(
            digisyfoRepository = FakeDigisyfoRepository(listOf(NærmesteLederKobling("leder1", "100000001"))),
            altinnTilgangerM2MClient = object : AltinnTilgangerM2MClient {
                override suspend fun hentAltinnTilganger(fnr: String) =
                    AltinnTilgangerMock.medTilganger(orgnr = "100000001", ressurs = SYKMELDING).copy(isError = true)
            },
        ).kjør(parallellitet = 1)

        assertEquals(Telling(totalt = 1, feilet = 1), resultat.perKobling)
        assertEquals(Telling(totalt = 1, feilet = 1), resultat.perLeder)
    }

    @Test
    fun `engangsjobb kjøres ikke når den allerede er reservert`() = runTest {
        val repo = FakeEngangsjobbRepository(reservert = mutableSetOf("jobb"))
        var kjørt = false

        kjørEngangsjobb(repo, "jobb") { kjørt = true }

        assertFalse(kjørt)
        assertEquals(setOf("jobb"), repo.reservert)
    }

    @Test
    fun `engangsjobb beholder reservasjonen når den lykkes`() = runTest {
        val repo = FakeEngangsjobbRepository()
        var kjørt = false

        kjørEngangsjobb(repo, "jobb") { kjørt = true }

        assertTrue(kjørt)
        assertEquals(setOf("jobb"), repo.reservert)
    }

    @Test
    fun `engangsjobb frigir reservasjonen når den feiler`() = runTest {
        val repo = FakeEngangsjobbRepository()

        kjørEngangsjobb(repo, "jobb") { throw RuntimeException("krasj") }

        assertEquals(emptySet(), repo.reservert)
    }

    @Test
    fun `engangsjobb frigir reservasjonen når den avbrytes`() = runTest {
        val repo = FakeEngangsjobbRepository()

        assertFailsWith<CancellationException> {
            kjørEngangsjobb(repo, "jobb") { throw CancellationException("avbrutt") }
        }

        assertEquals(emptySet(), repo.reservert)
    }
}

private class FakeEngangsjobbRepository(
    val reservert: MutableSet<String> = mutableSetOf(),
) : EngangsjobbRepository {
    override suspend fun reserver(navn: String) = reservert.add(navn)
    override suspend fun frigi(navn: String) {
        reservert.remove(navn)
    }
}

private class FakeDigisyfoRepository(val koblinger: List<NærmesteLederKobling>) : DigisyfoRepository {
    override suspend fun alleNærmesteLederKoblinger() = koblinger

    override suspend fun virksomheterOgSykmeldte(nærmestelederFnr: String) =
        TODO("Not yet implemented")

    override suspend fun processNærmesteLederEvent(hendelse: NarmesteLederHendelse) =
        TODO("Not yet implemented")

    override suspend fun processSykmeldingEvent(records: List<Pair<String?, SykmeldingHendelse?>>) =
        TODO("Not yet implemented")

    override suspend fun deleteOldSykmelding(today: LocalDate) =
        TODO("Not yet implemented")
}
