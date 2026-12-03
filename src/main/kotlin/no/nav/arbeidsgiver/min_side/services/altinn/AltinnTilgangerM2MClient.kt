package no.nav.arbeidsgiver.min_side.services.altinn

import io.ktor.client.*
import io.ktor.client.call.*
import io.ktor.client.plugins.*
import io.ktor.client.plugins.contentnegotiation.*
import io.ktor.client.request.*
import io.ktor.http.*
import io.ktor.serialization.kotlinx.json.*
import kotlinx.serialization.Serializable
import no.nav.arbeidsgiver.min_side.infrastruktur.AzureAdTokenProvider
import no.nav.arbeidsgiver.min_side.infrastruktur.Miljø.Companion.clusterName
import no.nav.arbeidsgiver.min_side.infrastruktur.defaultJson

/**
 * Oppslag av Altinn-tilganger for en bruker uten innlogget bruker i flyten (Entra ID M2M).
 */
interface AltinnTilgangerM2MClient {
    companion object {
        val targetScope = "api://$clusterName.fager.arbeidsgiver-altinn-tilganger/.default"
    }

    suspend fun hentAltinnTilganger(fnr: String): AltinnTilganger
}

class AltinnTilgangerM2MClientImpl(
    defaultHttpClient: HttpClient,
    private val tokenProvider: AzureAdTokenProvider,
) : AltinnTilgangerM2MClient {

    private val httpClient = defaultHttpClient.config {
        expectSuccess = true

        install(ContentNegotiation) {
            json(defaultJson)
        }

        install(HttpTimeout) {
            requestTimeoutMillis = 120_000
        }
    }

    override suspend fun hentAltinnTilganger(fnr: String): AltinnTilganger {
        val token = tokenProvider.token(AltinnTilgangerM2MClient.targetScope).fold(
            onSuccess = { it.accessToken },
            onError = { throw RuntimeException("Failed to fetch token: ${it.status} ${it.error}") }
        )

        return httpClient.post {
            url {
                takeFrom(AltinnTilgangerService.ingress)
                path("/m2m/altinn-tilganger")
            }
            contentType(ContentType.Application.Json)
            accept(ContentType.Application.Json)
            bearerAuth(token)
            setBody(AltinnTilgangerM2MRequest(fnr = fnr))
        }.body()
    }
}

@Serializable
data class AltinnTilgangerM2MRequest(
    val fnr: String,
)
