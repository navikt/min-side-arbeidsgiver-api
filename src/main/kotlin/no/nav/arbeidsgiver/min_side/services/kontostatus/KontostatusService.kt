package no.nav.arbeidsgiver.min_side.services.kontostatus

import kotlinx.serialization.Serializable
import no.nav.arbeidsgiver.min_side.services.altinn.AltinnTilgangerService

const val kontonummerTilgang = "nav_utbetaling_endre-kontonummer-refusjon-arbeidsgiver"

class KontostatusService(
    val kontoregisterClient: KontoregisterClient,
    val altinnTilgangerService: AltinnTilgangerService
) {

    suspend fun getKontonummerStatus(
        body: StatusRequest,
    ) = when (kontoregisterClient.hentKontonummer(body.virksomhetsnummer)) {
        null -> StatusResponse(KontonummerStatus.MANGLER_KONTONUMMER)
        else -> StatusResponse(KontonummerStatus.OK)
    }

    /**
     * Henter kontonummer for en gitt organisasjon.
     * Kontonummer tilgangstyres på overordnet enhet, ikke på underenhet.
     * Dersom bruker har tilgang på overordnet enhet, har hen også tilgang på underenhet (https://nav-it.slack.com/archives/CKZADNFBP/p1736263494923189)
     *
     * Bruker må ha tilgangen på [OppslagRequest.orgnrForTilgangstyring], og
     * [OppslagRequest.orgnrForOppslag] må være samme enhet eller ligge under den i brukerens hierarki.
     */
    suspend fun getKontonummer(
        body: OppslagRequest,
        fnr: String,
        token: String
    ): OppslagResponse? {
        val tilganger = altinnTilgangerService.hentAltinnTilganger(fnr, token)
        if (!tilganger.harTilgang(body.orgnrForTilgangstyring, kontonummerTilgang)) {
            return null
        }
        if (!tilganger.erIOrganisasjonstre(rot = body.orgnrForTilgangstyring, orgnr = body.orgnrForOppslag)) {
            return null
        }
        return when (val oppslag = kontoregisterClient.hentKontonummer(body.orgnrForOppslag)) {
            null -> OppslagResponse(KontonummerStatus.MANGLER_KONTONUMMER)
            else -> OppslagResponse(
                status = KontonummerStatus.OK,
                kontonummer = oppslag.kontonr,
                orgnr = oppslag.mottaker
            )
        }
    }

    @Serializable
    data class StatusRequest(val virksomhetsnummer: String)
    @Serializable
    data class StatusResponse(val status: KontonummerStatus)


    @Serializable
    data class OppslagRequest(val orgnrForTilgangstyring: String, val orgnrForOppslag: String)

    @Serializable
    data class OppslagResponse(
        val status: KontonummerStatus,
        val kontonummer: String? = null,
        val orgnr: String? = null
    )

    enum class KontonummerStatus {
        OK,
        MANGLER_KONTONUMMER,
    }
}
