package no.nav.arbeidsgiver.min_side.services.altinn

import io.ktor.serialization.kotlinx.json.*
import io.ktor.server.application.*
import io.ktor.server.plugins.contentnegotiation.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import no.nav.arbeidsgiver.min_side.AltinnTilgangerMock
import no.nav.arbeidsgiver.min_side.infrastruktur.AzureAdTokenProvider
import no.nav.arbeidsgiver.min_side.infrastruktur.TokenResponse
import no.nav.arbeidsgiver.min_side.infrastruktur.resolve
import no.nav.arbeidsgiver.min_side.infrastruktur.runTestApplication
import org.skyscreamer.jsonassert.JSONAssert
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AltinnTilgangerM2MClientTest {

    @Test
    fun `henter tilganger for fnr med azure m2m-token`() {
        val capturedBody = AtomicReference<String>()
        val capturedAuth = AtomicReference<String>()
        val capturedScope = AtomicReference<String>()

        runTestApplication(
            externalServicesCfg = {
                hosts(AltinnTilgangerService.ingress) {
                    install(ContentNegotiation) { json() }
                    routing {
                        post("m2m/altinn-tilganger") {
                            capturedAuth.set(call.request.header("Authorization"))
                            capturedBody.set(call.receiveText())
                            call.respond(
                                AltinnTilgangerMock.medTilganger(
                                    orgnr = "910825496",
                                    ressurs = "nav_sykepenger_sykmelding",
                                )
                            )
                        }
                    }
                }
            },
            dependenciesCfg = {
                provide<AzureAdTokenProvider> {
                    object : AzureAdTokenProvider {
                        override suspend fun token(target: String, additionalParameters: Map<String, String>) =
                            TokenResponse.Success("m2m-token", 3600).also { capturedScope.set(target) }
                    }
                }
                provide<AltinnTilgangerM2MClient>(AltinnTilgangerM2MClientImpl::class)
            },
        ) {
            val tilganger = resolve<AltinnTilgangerM2MClient>().hentAltinnTilganger("11111111111")

            assertTrue(tilganger.harTilgang("910825496", "nav_sykepenger_sykmelding"))
            assertEquals("Bearer m2m-token", capturedAuth.get())
            assertEquals(AltinnTilgangerM2MClient.targetScope, capturedScope.get())
            JSONAssert.assertEquals(
                //language=JSON
                """{ "fnr": "11111111111" }""",
                capturedBody.get(),
                true
            )
        }
    }
}
